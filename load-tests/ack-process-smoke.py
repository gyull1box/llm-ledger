import argparse
import hashlib
import json
import re
import subprocess
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid
from datetime import datetime, timedelta, timezone
from pathlib import Path


ACCOUNT = str(uuid.uuid4())
OTHER = str(uuid.uuid4())
TOKEN = "A" * 43
OTHER_TOKEN = "B" * 43
WAIT_SECONDS = 5
URL = "http://127.0.0.1:8080"


def request(path, data=None, headers=None, token=TOKEN):
    request_headers = {"Authorization": f"Bearer {token}", **(headers or {})}
    if data is not None:
        request_headers["Content-Type"] = "application/json"
    return urllib.request.urlopen(urllib.request.Request(
        URL + path,
        data=None if data is None else json.dumps(data).encode(),
        headers=request_headers,
    ), timeout=15)


def event_stream(request_id):
    return request("/v1/chat/completions", {
        "model": "gateway", "messages": [{"role": "user", "content": "hello"}],
        "max_tokens": 32, "cache": False, "stream": True,
    }, {"Idempotency-Key": request_id, "X-User-Id": ACCOUNT, "X-Settlement-Mode": "client-ack"})


def events(stream):
    for line in stream:
        if line.startswith(b"data:"):
            data = line[5:].strip()
            if data == b"[DONE]":
                return
            yield json.loads(data)


def acknowledge(request_id, event, token=TOKEN):
    try:
        with request(f"/v1/chat/completions/{request_id}/ack",
                     {"sequence": event["sequence"], "receipt": event["receipt"]}, token=token) as result:
            return result.status
    except urllib.error.HTTPError as failure:
        return failure.code


def await_record(request_id, reconnect_grace=0):
    started = time.monotonic()
    end = started + 25
    while time.monotonic() < end:
        try:
            with request(f"/v1/credits/{ACCOUNT}/settlements/{request_id}") as response:
                settlement = json.load(response)["settlement"]
        except urllib.error.HTTPError as error:
            if error.code != 500 or time.monotonic() >= started + reconnect_grace:
                raise
            error.close()
            time.sleep(.2)
            continue
        if settlement["state"] == "RECORDED":
            assert settlement["heldCredits"] == settlement["settledCredits"] + settlement["releasedCredits"]
            return settlement
        time.sleep(.2)
    raise AssertionError("Settlement did not reach the durable ledger")


def postgres(statement):
    return subprocess.check_output(["docker", "compose", "exec", "-T", "postgres", "psql",
        "-v", "ON_ERROR_STOP=1", "-X", "-A", "-t", "-U", "gateway", "-d", "gateway",
        "-c", statement], text=True).strip()


def get_json(path):
    with request(path) as response:
        return json.load(response)


def assert_ledger_views(expected):
    rows = json.loads(postgres(f"""
        SELECT json_agg(row_to_json(entry) ORDER BY settled_at DESC, request_id DESC)
        FROM (
            SELECT idempotency_key AS request_id, settled_at, charged_credits, released_credits, streamed_tokens
            FROM settlement_ledger WHERE user_id = '{ACCOUNT}'
        ) AS entry
    """))
    assert {row["request_id"] for row in rows} == set(expected)
    root = f"/v1/credits/{ACCOUNT}"
    path = root + "/settlements?limit=1"
    for index, row in enumerate(rows):
        page = get_json(path)
        assert len(page["entries"]) == 1, page
        entry = page["entries"][0]
        assert entry["requestId"] == row["request_id"], entry
        recorded = entry["settlement"]
        assert recorded == expected[row["request_id"]], entry
        assert recorded["settledCredits"] == row["charged_credits"], entry
        assert recorded["releasedCredits"] == row["released_credits"], entry
        assert recorded["streamedTokens"] == row["streamed_tokens"], entry
        cursor = page.get("nextCursor")
        if index == len(rows) - 1:
            assert cursor is None, page
        else:
            assert cursor["requestId"] == row["request_id"], cursor
            path = root + "/settlements?" + urllib.parse.urlencode({
                "limit": 1, "before": cursor["settledAt"], "beforeRequestId": cursor["requestId"],
            })
    now = datetime.now(timezone.utc)
    usage = get_json(root + "/usage?" + urllib.parse.urlencode({
        "from": (now - timedelta(hours=1)).isoformat(), "to": (now + timedelta(hours=1)).isoformat(),
    }))["groups"]
    for api_field, sql_field in (("chargedCredits", "charged_credits"),
                                 ("releasedCredits", "released_credits"), ("streamedTokens", "streamed_tokens")):
        assert sum(group[api_field] for group in usage) == sum(row[sql_field] for row in rows), usage
    assert sum(group["requests"] for group in usage) == len(rows), usage
    print("Ledger views: request lookup, paged history, and usage totals reconcile with PostgreSQL", flush=True)


def start(log):
    app = subprocess.Popen(["java", "-jar", str(next(Path("build/libs").glob("*.jar"))),
        "--gateway.authentication.enabled=true",
        "--gateway.settlement.ack-projects=qa",
        "--gateway.settlement.metrics-delay=PT0.2S",
        "--gateway.settlement.alert.stale-after=PT3S",
        "--management.endpoints.web.exposure.include=health,metrics",
        f"--gateway.settlement.ack-wait=PT{WAIT_SECONDS}S",
        "--gateway.authentication.credentials[0].project-id=qa",
        f"--gateway.authentication.credentials[0].user-id={ACCOUNT}",
        f"--gateway.authentication.credentials[0].token-sha256={hashlib.sha256(TOKEN.encode()).hexdigest()}",
        "--gateway.authentication.credentials[1].project-id=qa",
        f"--gateway.authentication.credentials[1].user-id={OTHER}",
        f"--gateway.authentication.credentials[1].token-sha256={hashlib.sha256(OTHER_TOKEN.encode()).hexdigest()}",
    ], stdout=log, stderr=subprocess.STDOUT)
    end = time.monotonic() + 35
    try:
        while time.monotonic() < end:
            if app.poll() is not None:
                raise AssertionError("Gateway failed to start")
            try:
                with request("/actuator/health") as result:
                    if json.load(result)["status"] == "UP":
                        return app
            except (OSError, urllib.error.URLError):
                time.sleep(.25)
        raise AssertionError("Gateway health endpoint did not become ready")
    except BaseException:
        stop(app)
        raise


def stop(app):
    if app is not None and app.poll() is None:
        app.kill()
        app.wait(timeout=10)


def redis(*arguments):
    return subprocess.check_output(["docker", "compose", "exec", "-T", "redis",
        "redis-cli", "--raw", *arguments], text=True).strip()


def await_metric(name, expected, *tags, require_fresh=True):
    query = "?" + urllib.parse.urlencode([("tag", value) for value in tags]) if tags else ""
    deadline = time.monotonic() + 10
    while time.monotonic() < deadline:
        metric = get_json("/actuator/metrics/" + name + query)
        value = metric["measurements"][0]["value"]
        if value == expected:
            if require_fresh:
                age = get_json("/actuator/metrics/settlement.metrics.sample.age")["measurements"][0]["value"]
                assert 0 <= age < 5, age
            return
        time.sleep(.1)
    raise AssertionError(f"{name} did not reach {expected}; last value was {value}")


def exercise_outbox_metrics():
    await_metric("settlement.outbox.pending", 0)
    marker = str(uuid.uuid4())
    future = int(time.time() * 1000) + 60_000
    redis("ZADD", "billing:outbox", str(future), marker)
    try:
        await_metric("settlement.outbox.pending", 1)
        await_metric("settlement.outbox.ready.delay", 0)
    finally:
        redis("ZREM", "billing:outbox", marker)
    await_metric("settlement.outbox.pending", 0)
    print("Queue metrics: outbox depth reflected a deferred entry and drained to zero", flush=True)


def exercise_database_outage():
    request_id = str(uuid.uuid4())
    with event_stream(request_id) as stream:
        terminal = list(events(stream))[-1]
    balance_key = "user:credit:" + ACCOUNT
    journal = "billing:request:" + request_id
    held_state = get_json(f"/v1/credits/{ACCOUNT}/settlements/{request_id}")["settlement"]
    balance_before = int(redis("GET", balance_key)) + held_state["heldCredits"]

    subprocess.run(["docker", "compose", "stop", "--timeout", "2", "postgres"], check=True)
    try:
        accepted_at = time.monotonic()
        assert acknowledge(request_id, terminal) == 204
        deadline = accepted_at + 30
        while time.monotonic() < deadline:
            if int(redis("XLEN", "settlement:dlq")) and not redis("ZSCORE", "billing:outbox", request_id):
                break
            time.sleep(.25)
        else:
            raise AssertionError("Settlement did not move to the dead-letter stream")
        await_metric("settlement.dlq.pending", 1)
        await_metric("settlement.alert.active", 1, "condition:DEAD_LETTERS")
        assert redis("HGET", journal, "state") == "SETTLED"
        assert redis("HGET", journal, "outcome") == "COMPLETED"
        expected_charge = int(redis("HGET", journal, "charged"))
        expected_tokens = int(redis("HGET", journal, "tokens"))
        assert 0 < expected_charge <= held_state["heldCredits"] and expected_tokens > 0
        assert int(redis("GET", balance_key)) == balance_before - expected_charge
        print(f"Database outage: DLQ isolated one finalized charge after {time.monotonic() - accepted_at:.2f}s", flush=True)
    finally:
        subprocess.run(["docker", "compose", "up", "-d", "--wait", "postgres"], check=True)
    restored_at = time.monotonic()
    recorded = await_record(request_id, reconnect_grace=5)
    assert recorded["outcome"] == "COMPLETED" and recorded["settledCredits"] == expected_charge, recorded
    assert recorded["streamedTokens"] == expected_tokens, recorded
    deadline = time.monotonic() + 10
    while int(redis("XLEN", "settlement:dlq")):
        if time.monotonic() >= deadline:
            raise AssertionError("Recovered dead-letter record was not acknowledged")
        time.sleep(.25)
    await_metric("settlement.dlq.pending", 0)
    await_metric("settlement.alert.active", 0, "condition:DEAD_LETTERS")
    await_metric("settlement.outbox.pending", 0)
    assert not redis("ZSCORE", "billing:outbox", request_id)
    assert int(redis("GET", balance_key)) == balance_before - expected_charge
    assert postgres(f"SELECT count(*) FROM settlement_ledger WHERE idempotency_key = '{request_id}'") == "1"
    with request(f"/v1/credits/{ACCOUNT}") as response:
        credits = json.load(response)
    assert credits["balanceCredits"] == int(postgres(
        f"SELECT balance_credits FROM user_credits WHERE user_id = '{ACCOUNT}'"))
    print(f"Database recovery: one ledger row, matching balances, and empty retry queues after {time.monotonic() - restored_at:.2f}s", flush=True)
    return request_id, recorded


def exercise_sample_alert():
    subprocess.run(["docker", "compose", "pause", "redis"], check=True)
    try:
        await_metric("settlement.alert.active", 1, "condition:STALE_SAMPLE", require_fresh=False)
    finally:
        subprocess.run(["docker", "compose", "unpause", "redis"], check=True)
    await_metric("settlement.alert.active", 0, "condition:STALE_SAMPLE")
    deadline = time.monotonic() + 5
    while time.monotonic() < deadline:
        log = Path("build/ack-process-gateway.log").read_text()
        if all(f"Settlement alert resolved: condition={condition}" in log
               for condition in ("DEAD_LETTERS", "STALE_SAMPLE")):
            for condition in ("DEAD_LETTERS", "STALE_SAMPLE"):
                assert log.count(f"Settlement alert opened: condition={condition}") == 1, condition
                assert log.count(f"Settlement alert resolved: condition={condition}") == 1, condition
                for transition in ("opened", "resolved"):
                    await_metric("settlement.alert.transitions", 1, f"condition:{condition}", f"transition:{transition}")
            print("Settlement alerts: logs and counters show one open and one resolution per condition", flush=True)
            return
        time.sleep(.1)
    raise AssertionError("Settlement alert transitions were not recorded")


def exercise_privacy_browser():
    from playwright.sync_api import expect, sync_playwright

    path = f"/v1/credits/{ACCOUNT}"
    before = get_json(path)["balanceCredits"]
    prompt = "고객명: 홍길동, 연락처: 01012345678, 계좌 123-45-678901, 결제액 125,000원을 요약해 줘."
    edited_prompt = "고객명: [제외], 연락처: 회신 완료, 계좌 내부 대조 결과 일치, 결제액 125,000원을 요약해 줘."
    masked_prompt = "고객명: <NAME_1>, 연락처: <PHONE_1>, 계좌 <ACCOUNT_1>, 결제액 125,000원을 요약해 줘."

    def is_completion(response):
        return response.url == URL + "/v1/chat/completions"

    def delivered_messages():
        with urllib.request.urlopen("http://127.0.0.1:8089/__admin/requests", timeout=5) as response:
            return [json.loads(event["request"]["body"])["messages"][-1]["content"]
                    for event in json.load(response)["requests"]
                    if event["request"]["url"] == "/v1/chat/completions"]

    with sync_playwright() as playwright:
        browser = playwright.chromium.launch()
        page = browser.new_page()
        page.goto(URL + "/privacy-chat/index.html")
        page.locator("#user").evaluate("(element, value) => element.value = value", ACCOUNT)
        page.locator("#token").evaluate("(element, value) => element.value = value", TOKEN)
        page.get_by_label("메시지", exact=True).fill(prompt)

        with page.expect_response(is_completion) as review_response:
            page.get_by_role("button", name="요청 검토").click()
        assert review_response.value.status == 428
        expect(page.locator("#preview")).to_contain_text(masked_prompt)
        optimized_masked = page.locator("#preview").text_content()
        expect(page.locator("#estimated-hold")).to_be_visible()
        page.get_by_role("button", name="취소", exact=True).click()
        expect(page.locator("#review")).to_be_hidden()
        assert get_json(path)["balanceCredits"] == before

        with page.expect_response(is_completion) as review_response:
            page.get_by_role("button", name="요청 검토").click()
        assert review_response.value.status == 428
        page.get_by_text("민감정보 항목별 처리", exact=True).click()
        page.get_by_label("<NAME_1> 처리 방식", exact=True).select_option("omit")
        page.get_by_label("<PHONE_1> 처리 방식", exact=True).select_option("replace")
        expect(page.get_by_role("button", name="가명 처리 후 실행")).to_be_disabled()
        page.get_by_role("button", name="가명본 편집", exact=True).click()
        expect(page.locator("#review")).to_be_visible()
        page.get_by_label("<PHONE_1> 처리 방식", exact=True).select_option(label="회신 완료")
        page.get_by_label("<ACCOUNT_1> 처리 방식", exact=True).select_option(label="내부 대조 결과 일치")
        expect(page.locator("#preview")).to_contain_text(edited_prompt)
        optimized_edited = page.locator("#preview").text_content()
        page.get_by_role("button", name="가명본 편집", exact=True).click()
        expect(page.get_by_label("메시지", exact=True)).to_have_value(optimized_edited)
        expect(page.locator("#review")).to_be_hidden()
        assert get_json(path)["balanceCredits"] == before
        assert not delivered_messages()
        with page.expect_response(is_completion) as edited_review:
            page.get_by_role("button", name="요청 검토").click()
        assert edited_review.value.status == 200
        assert edited_review.value.json()["estimatedHoldCredits"] > 0
        assert not delivered_messages()
        with page.expect_response(is_completion) as edited_execution:
            page.get_by_role("button", name="승인 후 실행").click()
        assert edited_execution.value.status == 200
        edited_request = edited_execution.value.request
        assert edited_request.headers["idempotency-key"] != review_response.value.request.headers["idempotency-key"]
        assert "x-privacy-approval" not in edited_request.headers
        assert edited_request.post_data_json["messages"][0]["content"] == optimized_edited
        expect(page.locator("#answer")).to_have_text(optimized_edited)
        edited_id = edited_request.headers["idempotency-key"]
        page.get_by_label("메시지", exact=True).fill(prompt)

        with page.expect_response(is_completion) as review_response:
            page.get_by_role("button", name="요청 검토").click()
        assert review_response.value.status == 428
        request_id = review_response.value.request.headers["idempotency-key"]
        approval = review_response.value.json()["review"]["approvalId"]
        expect(page.locator("#approval-expiry-time")).to_be_visible()
        expect(page.locator("#approval-expiry-time")).to_have_attribute("datetime", re.compile(r"T\d{2}:\d{2}:\d{2}"))
        before_expired = get_json(path)["balanceCredits"]
        delivered_before_expired = delivered_messages()

        def send_expired_approval(route):
            headers = route.request.headers
            headers["x-privacy-approval"] = "1." + approval.split(".", 1)[1]
            route.continue_(headers=headers)

        page.route("**/v1/chat/completions", send_expired_approval, times=1)
        with page.expect_response(is_completion) as expired:
            page.get_by_role("button", name="가명 처리 후 실행").click()
        assert expired.value.status == 428
        assert expired.value.json()["review"]["approvalId"] != "1." + approval.split(".", 1)[1]
        expect(page.locator("#status")).to_contain_text("새 미리보기를 확인해 주세요.")
        assert get_json(path)["balanceCredits"] == before_expired
        assert delivered_messages() == delivered_before_expired

        with page.expect_response(is_completion) as execution:
            page.get_by_role("button", name="가명 처리 후 실행").click()
        assert execution.value.status == 200
        assert execution.value.request.headers["idempotency-key"] == request_id
        expect(page.locator("#answer")).to_have_text(optimized_masked)
        records = [await_record(edited_id), await_record(request_id)]
        expect(page.locator("#charged-credits")).to_have_text(f'{records[-1]["settledCredits"]:,} 크레딧')
        expect(page.locator("#released-credits")).to_have_text(f'{records[-1]["releasedCredits"]:,} 크레딧')
        expect(page.locator("#credit-bar")).to_be_visible()
        browser.close()

    assert all(record["outcome"] == "COMPLETED" and record["settledCredits"] > 0 for record in records), records
    charge = sum(record["settledCredits"] for record in records)
    assert get_json(path)["balanceCredits"] == before - charge
    assert int(postgres(f"SELECT balance_credits FROM user_credits WHERE user_id = '{ACCOUNT}'")) == before - charge
    for settled_id in (edited_id, request_id):
        assert postgres(f"SELECT count(*) FROM settlement_ledger WHERE idempotency_key = '{settled_id}'") == "1"
    assert set(delivered_messages()) == {optimized_edited, optimized_masked}
    print(f"Chromium privacy chat: selected values delivered, balance {before} -> {before - charge}, one ledger row per request", flush=True)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--verify-outage", action="store_true",
                        help="Interrupt PostgreSQL and Redis in the isolated test Compose project.")
    parser.add_argument("--verify-privacy-browser", action="store_true",
                        help="Run only the Chromium privacy approval and billing scenario.")
    options = parser.parse_args()
    starting_credits = 10000 if options.verify_privacy_browser else 2000
    subprocess.run(["docker", "compose", "exec", "-T", "postgres", "psql", "-v", "ON_ERROR_STOP=1",
        "-U", "gateway", "-d", "gateway", "-c",
        f"INSERT INTO user_credits(user_id, balance_credits) VALUES "
        f"('{ACCOUNT}', {starting_credits}), ('{OTHER}', {starting_credits})"],
        check=True)
    with open("build/ack-process-gateway.log", "w+") as log:
        app = None
        try:
            app = start(log)
            if options.verify_privacy_browser:
                exercise_privacy_browser()
                return
            normal_id = str(uuid.uuid4())
            with event_stream(normal_id) as stream:
                chunks = list(events(stream))
            held = get_json(f"/v1/credits/{ACCOUNT}/settlements/{normal_id}")["settlement"]
            assert held["state"] == "HELD" and held["heldCredits"] > 0, held
            assert [event["sequence"] for event in chunks] == [1, 2, 3]
            assert acknowledge(normal_id, chunks[0], OTHER_TOKEN) == 404
            forged = {**chunks[0], "receipt": ("B" if chunks[0]["receipt"][0] == "A" else "A") +
                      chunks[0]["receipt"][1:]}
            assert acknowledge(normal_id, forged) == 400
            assert acknowledge(normal_id, chunks[1]) == 204
            assert acknowledge(normal_id, chunks[0]) == 204
            assert acknowledge(normal_id, chunks[1]) == 204
            assert acknowledge(normal_id, chunks[-1]) == 204
            normal = await_record(normal_id)
            assert normal["outcome"] == "COMPLETED" and normal["settledCredits"] > 3
            print("HTTP SSE: final, duplicate, out-of-order, forged and other-user ACK verified", flush=True)

            boundary_id = str(uuid.uuid4())
            with event_stream(boundary_id) as stream:
                boundary = list(events(stream))[-1]
            time.sleep(WAIT_SECONDS - .01)
            status = acknowledge(boundary_id, boundary)
            assert status in (204, 404), status
            boundary_record = await_record(boundary_id)
            assert boundary_record["outcome"] == ("COMPLETED" if status == 204 else "EXPIRED_RECLAIMED"), boundary_record
            if status == 404:
                assert boundary_record["settledCredits"] == 0, boundary_record
            print("HTTP SSE: final ACK at the deadline produced one consistent ledger outcome", flush=True)

            recovered_id = str(uuid.uuid4())
            with event_stream(recovered_id) as stream:
                first = next(events(stream))
                assert first["choices"][0]["delta"]["content"] == "Hello"
                assert acknowledge(recovered_id, first) == 204
            stop(app)
            app = start(log)
            recovered = await_record(recovered_id)
            assert recovered["outcome"] == "FAILED", recovered
            assert recovered["streamedTokens"] == 1 and recovered["settledCredits"] == 3, recovered
            with request(f"/v1/credits/{ACCOUNT}") as response:
                credits = json.load(response)
            assert credits["settlement"]["requests"] == 3, credits
            assert credits["balanceCredits"] == starting_credits - normal["settledCredits"] - boundary_record["settledCredits"] - recovered["settledCredits"], credits
            print("HTTP SSE: disconnected stream recovered after JVM kill/restart without additional charge", flush=True)
            expected = {normal_id: normal, boundary_id: boundary_record, recovered_id: recovered}
            if options.verify_outage:
                exercise_outbox_metrics()
                outage_id, outage = exercise_database_outage()
                expected[outage_id] = outage
            assert_ledger_views(expected)
            if options.verify_outage:
                exercise_sample_alert()
        except BaseException:
            log.flush()
            log.seek(0)
            print(log.read()[-12000:])
            raise
        finally:
            stop(app)


if __name__ == "__main__":
    main()
