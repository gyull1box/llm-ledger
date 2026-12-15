"use strict";

const byId = (id) => document.getElementById(id);
const form = byId("chat");
const fields = [...form.querySelectorAll("input, textarea")];
const status = byId("status");
const review = byId("review");
const preview = byId("preview");
const guidance = byId("guidance");
const guideOptions = byId("guide-options");
const approvalExpiry = byId("approval-expiry");
const approvalExpiryTime = byId("approval-expiry-time");
const expiryFormatter = new Intl.DateTimeFormat("ko-KR", { timeStyle: "medium" });
const suggestions = byId("suggestions");
const privacyItems = byId("privacy-items");
const privacyChoices = byId("privacy-choices");
const answer = byId("answer");
const completion = byId("completion");
const completionText = byId("completion-text");
const settlement = byId("settlement");
const settlementStatus = byId("settlement-status");
const settlementAmounts = byId("settlement-amounts");
const creditFormatter = new Intl.NumberFormat("ko-KR");
const choices = new Map();
let pending = null;
let busy = false;
let settlementCheck = null;

function clearResult() {
  clearGuidance();
  settlementCheck?.abort();
  settlementCheck = null;
  settlement.hidden = true;
  settlementAmounts.hidden = true;
  byId("credit-bar").hidden = true;
  answer.hidden = true;
  answer.textContent = "";
  completion.hidden = true;
  completionText.textContent = "";
}

function clearGuidance() {
  guidance.hidden = true;
  guideOptions.replaceChildren();
  byId("result-title").textContent = "최적화 프롬프트";
}

function showGuidance(reason, feedback) {
  clearReview();
  byId("result-title").textContent = "요청 보완 안내";
  status.textContent = reason.message;
  const detail = byId("guidance-detail");
  const questions = feedback.filter(item => item.type === "CLARIFICATION_QUESTION").map(item => item.message);
  detail.textContent = questions.length ? questions.join("\n") : feedback.find(item => item.type === "MISSING_CONSTRAINTS")?.message ?? "";
  detail.hidden = !detail.textContent;
  const field = byId("prompt");
  for (const { message } of feedback.filter(item => item.type === "GUIDE_EXAMPLE")) {
    const button = document.createElement("button");
    button.type = "button";
    button.className = "secondary";
    const label = document.createElement("strong");
    const example = document.createElement("span");
    const separator = message.indexOf(": ");
    label.textContent = message.slice(0, separator);
    example.textContent = message.slice(separator + 2);
    button.append(label, example);
    button.disabled = field.value.includes(message);
    button.addEventListener("click", () => {
      const prefix = field.value.endsWith("\n") || !field.value ? "" : "\n";
      if (field.value.length + prefix.length + message.length > field.maxLength) {
        status.textContent = "입력 한도를 초과합니다. 메시지 일부를 줄인 뒤 다시 선택해 주세요.";
        return;
      }
      field.value += prefix + message;
      button.disabled = true;
      field.focus();
      field.setSelectionRange(field.value.length - example.textContent.length, field.value.length);
      status.textContent = "항목을 추가했습니다. 선택한 부분을 실제 조건으로 바꿔 주세요.";
    });
    guideOptions.append(button);
  }
  byId("guide-help").hidden = !guideOptions.childElementCount;
  guidance.hidden = false;
}

async function showSettlement(request) {
  const check = new AbortController();
  settlementCheck = check;
  const signal = AbortSignal.any([check.signal, AbortSignal.timeout(10000)]);
  const user = encodeURIComponent(request.user);
  const id = encodeURIComponent(request.id);
  const headers = new Headers({ Accept: "application/json" });
  if (request.token) headers.set("Authorization", "Bearer " + request.token);
  settlement.hidden = false;
  settlementStatus.textContent = "원장 기록을 기다리고 있습니다.";
  try {
    while (!signal.aborted) {
      const response = await fetch(`../../v1/credits/${user}/settlements/${id}`, {
        headers,
        signal,
        cache: "no-store",
        redirect: "error",
      });
      if (response.ok) {
        const { settlement: record } = await response.json();
        if (check.signal.aborted) return;
        if (record.state === "RECORDED") {
          byId("charged-credits").textContent = creditFormatter.format(record.settledCredits) + " 크레딧";
          byId("released-credits").textContent = creditFormatter.format(record.releasedCredits) + " 크레딧";
          settlementAmounts.hidden = false;
          settlementStatus.textContent = "요청에 확보한 크레딧";
          const held = record.settledCredits + record.releasedCredits;
          if (held > 0) {
            byId("charged-bar").style.width = (100 * record.settledCredits / held) + "%";
            byId("released-bar").style.width = (100 * record.releasedCredits / held) + "%";
            byId("credit-bar").hidden = false;
          }
          const available = byId("available-credits");
          available.textContent = "확인 중";
          try {
            const balance = await fetch(`../../v1/credits/${user}`, { headers, signal, cache: "no-store" });
            if (!check.signal.aborted) available.textContent = balance.ok
              ? creditFormatter.format((await balance.json()).balanceCredits) + " 크레딧" : "확인할 수 없음";
          } catch {
            if (!check.signal.aborted) available.textContent = "확인할 수 없음";
          }
          return;
        }
      } else if (response.status !== 404 && response.status < 500) {
        break;
      }
      await new Promise((resolve) => setTimeout(resolve, 500));
    }
  } catch {
    if (check.signal.aborted) return;
  }
  if (!check.signal.aborted) settlementStatus.textContent = "아직 정산 내역을 확인하지 못했습니다.";
}

function updateControls() {
  const draftLocked = busy || pending !== null;
  for (const field of fields) {
    field.disabled = busy;
  }
  byId("send").disabled = draftLocked;
  byId("load-example").disabled = busy;
  for (const id of ["edit-masked", "edit"]) {
    byId(id).disabled = busy;
  }
  byId("approve").disabled = busy || [...choices.values()].some(({ mode }) => mode.value !== "keep");
  for (const { mode, replacement } of choices.values()) {
    mode.disabled = busy;
    replacement.disabled = busy;
  }
}

function clearReview() {
  pending = null;
  review.hidden = true;
  preview.textContent = "";
  byId("review-summary").hidden = true;
  byId("compiler-mode").hidden = true;
  byId("review-security").textContent = "";
  byId("review-basis").textContent = "";
  byId("estimated-hold").hidden = true;
  renderCostComparison(null);
  approvalExpiry.hidden = true;
  approvalExpiryTime.textContent = "";
  approvalExpiryTime.removeAttribute("datetime");
  suggestions.replaceChildren();
  privacyItems.open = false;
  privacyItems.hidden = true;
  privacyChoices.replaceChildren();
  choices.clear();
}

function showApprovalExpiry(value) {
  const expiry = new Date(typeof value === "number" ? value * 1000 : value ?? NaN);
  approvalExpiry.hidden = Number.isNaN(expiry.getTime());
  if (approvalExpiry.hidden) return;
  approvalExpiryTime.dateTime = expiry.toISOString();
  approvalExpiryTime.textContent = expiryFormatter.format(expiry);
}

// User-facing aliases keep distinct values separate without changing the gateway's SSE markers.
function displayToken(token) {
  return pending?.displayTags?.[token] ?? token;
}

function chosenText(display) {
  return pending.maskedText.replace(/<[A-Z_]+_\d+>|\[(?:PII|REDACTED)_[A-Z0-9_]+\]/g, (placeholder) => {
    const choice = choices.get(placeholder);
    const label = display ? displayToken(placeholder) : placeholder;
    if (choice?.mode.value === "omit") return "[제외]";
    if (choice?.mode.value === "replace") return choice.replacement.value.trim() || label;
    if (choice?.mode.value.startsWith("result:")) {
      return choice.internalResults[Number(choice.mode.value.slice("result:".length))] ?? placeholder;
    }
    return label;
  });
}

function refreshPreview() {
  preview.textContent = chosenText(true);
}

function showChoices(items) {
  choices.clear();
  privacyChoices.replaceChildren();
  privacyItems.hidden = items.length === 0;
  privacyItems.open = false;
  for (const { placeholder, replacementHint, internalResults = [] } of items) {
    const group = document.createElement("div");
    group.className = "privacy-choice";
    const mode = document.createElement("select");
    mode.setAttribute("aria-label", displayToken(placeholder) + " 처리 방식");
    mode.append(new Option("가명 유지", "keep"), new Option("제외", "omit"), new Option("대체 정보 입력", "replace"));
    if (internalResults.length > 0) {
      const group = document.createElement("optgroup");
      group.label = "내부 확인 결과";
      internalResults.forEach((result, index) => group.append(new Option(result, "result:" + index)));
      mode.append(group);
    }
    const replacement = document.createElement("input");
    replacement.setAttribute("aria-label", displayToken(placeholder) + " 대체 정보");
    replacement.placeholder = replacementHint;
    replacement.maxLength = byId("prompt").maxLength;
    replacement.autocomplete = "off";
    replacement.hidden = true;
    mode.addEventListener("change", () => {
      replacement.hidden = mode.value !== "replace";
      refreshPreview();
      updateControls();
      if (!replacement.hidden) replacement.focus();
    });
    replacement.addEventListener("input", refreshPreview);
    const token = document.createElement("code");
    token.textContent = displayToken(placeholder);
    group.append(token, mode, replacement);
    privacyChoices.append(group);
    const tokenInPlan = pending.maskedText.includes(placeholder) ? placeholder : displayToken(placeholder);
    choices.set(tokenInPlan, { mode, replacement, internalResults });
  }
  refreshPreview();
}

function renderCostComparison(comparison) {
  const section = byId("cost-comparison");
  const baselineSection = byId("baseline-cost");
  const rows = byId("cost-options");
  rows.replaceChildren();
  section.hidden = !comparison;
  baselineSection.hidden = !comparison;
  byId("baseline-total").textContent = "";
  byId("baseline-detail").textContent = "";
  if (!comparison) return;

  const usd = new Intl.NumberFormat("en-US", {
    style: "currency", currency: "USD", minimumFractionDigits: 2, maximumFractionDigits: 9,
  });
  const credits = (value) => creditFormatter.format(value) + " 크레딧";
  const baseline = comparison.baselineOriginal;
  byId("baseline-total").textContent = credits(baseline.totalEstimatedCredits)
    + " · " + usd.format(baseline.totalEstimatedCostUSD) + " · " + baseline.model;
  byId("baseline-detail").textContent =
    "입력 " + creditFormatter.format(baseline.inputTokens) + " 토큰 (" + credits(baseline.inputEstimatedCredits)
    + ") · 출력 상한 " + creditFormatter.format(baseline.outputTokens) + " 토큰 ("
    + credits(baseline.outputEstimatedCredits) + ")";

  for (const { optionId, estimate, selectable, savingBreakdown } of comparison.options) {
    const row = rows.insertRow();
    const heading = document.createElement("th");
    heading.scope = "row";
    heading.textContent = optionId === "OPT_1_MODEL_AND_PROMPT" ? "OPT_1 · 모델 + 프롬프트" : "OPT_2 · 프롬프트";
    row.append(heading);
    if (selectable && estimate) {
      const model = document.createElement("small");
      model.textContent = estimate.model;
      heading.append(model);
      const addCost = (credits, dollars, tokens) => {
        const cell = row.insertCell();
        cell.textContent = tokens == null ? "" : creditFormatter.format(tokens) + " 토큰";
        const amount = document.createElement(tokens == null ? "strong" : "small");
        amount.textContent = creditFormatter.format(credits) + " 크레딧";
        const converted = document.createElement("small");
        converted.textContent = usd.format(dollars);
        cell.append(amount, converted);
      };
      addCost(estimate.inputEstimatedCredits, estimate.inputEstimatedCostUSD, estimate.inputTokens);
      addCost(estimate.outputEstimatedCredits, estimate.outputEstimatedCostUSD, estimate.outputTokens);
      addCost(estimate.totalEstimatedCredits, estimate.totalEstimatedCostUSD);
    } else {
      const unavailable = row.insertCell();
      unavailable.colSpan = 3;
      unavailable.textContent = "선택 불가";
    }
    if (savingBreakdown) {
      const detail = rows.insertRow();
      detail.className = "cost-breakdown";
      const cell = detail.insertCell();
      cell.colSpan = 4;
      if (selectable && estimate) {
        const savings = document.createElement("span");
        savings.className = "cost-savings";
        const previous = baseline.totalEstimatedCredits;
        const current = estimate.totalEstimatedCredits;
        const delta = previous - current;
        const outcome = delta > 0 ? credits(delta) + " 절감 (" + (delta * 100 / previous).toFixed(1) + "%)"
          : delta < 0 ? credits(-delta) + " 증가" : "비용 변화 없음";
        const tokenDelta = (baseline.inputTokens + baseline.outputTokens) - (estimate.inputTokens + estimate.outputTokens);
        const tokenOutcome = tokenDelta === 0 ? "총 토큰 변화 없음"
          : "총 " + creditFormatter.format(Math.abs(tokenDelta)) + (tokenDelta > 0 ? " 토큰 감소" : " 토큰 증가");
        savings.textContent = credits(previous) + " → " + credits(current) + " · " + outcome + " · " + tokenOutcome;
        cell.append(savings, document.createElement("br"));
      }
      cell.append(savingBreakdown);
    }
  }
}

function showReviewSummary(feedback, deferred) {
  const source = feedback.find(item => item.type === "COMPILER_SOURCE")?.message;
  const sourceLabel = byId("compiler-source");
  sourceLabel.dataset.source = source ?? "LOCAL_FALLBACK";
  sourceLabel.textContent = source === "GEMINI"
    ? "Gemini API로 검토" : "Gemini를 사용할 수 없어 로컬 규칙으로 검토";
  const mode = feedback.find(item => item.type === "COMPILER_MODE")?.message;
  const label = { MODE_1: "정보 보완", MODE_2: "조건 보강", MODE_3: "의미 압축" }[mode];
  const badge = byId("compiler-mode");
  badge.hidden = !label;
  badge.textContent = label ? mode + " · " + label : "";
  const security = feedback.find(item => item.type === "PII_MASKED_WARNING");
  byId("review-security").textContent = "[보안] " + (security?.message ?? "해당 없음");
  const changes = new Set(["BOILERPLATE_REMOVED", "REDUNDANCY_DETECTED", "CONTEXT_REORDERED", "MISSING_CONSTRAINTS", "STYLE_CONSTRAINT", "COMPILER_RULE"]);
  const summary = deferred ? "정보 보완 전까지 실행 및 비용 절감 보류"
    : feedback.filter(item => changes.has(item.type)).map(item => item.message).join(" ");
  byId("review-basis").textContent = "[변환] " + (summary || "요청 문구 유지");
  byId("review-summary").hidden = false;
}

async function execute(request, approvalId, reviewOnly = false) {
  busy = true;
  updateControls();
  status.textContent = approvalId ? "가명으로 처리하고 있습니다." : "요청을 확인하고 있습니다.";
  let nextFocus;
  const reviewedPrompt = pending ? chosenText(true) : null;
  try {
    const headers = new Headers({
      "Content-Type": "application/json",
      "Accept": "application/json",
      "X-User-Id": request.user,
      "Idempotency-Key": request.id,
    });
    if (request.token) headers.set("Authorization", "Bearer " + request.token);
    if (reviewOnly) headers.set("X-Review-Only", "true");
    headers.set("X-Optimize-Reviewed", "true");
    if (approvalId) headers.set("X-Privacy-Approval", approvalId);
    const response = await fetch("../../v1/chat/completions", {
      method: "POST",
      headers,
      body: request.body,
      cache: "no-store",
      redirect: "error",
    });

    if (response.status === 428 || (reviewOnly && response.ok)) {
      const data = await response.json();
      const reason = data.feedback?.find(item => item.type === "BROAD_REQUEST" || item.type === "COST_GUARD");
      if (reason) {
        showGuidance(reason, data.feedback);
        showReviewSummary(data.feedback, true);
        nextFocus = guideOptions.querySelector("button:enabled");
        return;
      }
      const details = data.review;
      const maskedText = (data.maskedInput ?? details.maskedInput).messages.map((message) => message.content).join("\n\n");
      const quote = data.estimatedHoldCredits ?? pending?.quote;
      pending = { request, approvalId: details?.approvalId, maskedText, quote, displayTags: data.displayTags };
      status.textContent = data.message ?? (details
        ? "마스킹 결과와 예상 최대 크레딧을 확인하세요."
        : "민감정보 감지 항목이 없습니다. 예상 최대 크레딧을 확인하세요.");
      const retained = data.feedback?.find((item) => item.type === "ALREADY_OPTIMIZED");
      showReviewSummary(data.feedback ?? [], false);
      byId("preview-title").textContent = retained ? "2. 검토한 프롬프트" : "2. 최적화된 프롬프트";
      if (retained) status.textContent += " " + retained.message;
      const estimate = byId("estimated-hold");
      estimate.hidden = quote == null;
      if (quote != null) estimate.textContent = "예상 최대 " + creditFormatter.format(quote)
        + " 크레딧 · 미사용분은 실행 후 반환됩니다.";
      renderCostComparison(data.costComparison);
      byId("approve").textContent = details ? "가명 처리 후 실행" : "승인 후 실행";
      byId("edit-masked").hidden = !details;
      showApprovalExpiry(details?.expiresAt);
      showChoices(details?.items ?? []);
      const items = (details?.suggestions ?? []).map((text) => {
        const item = document.createElement("li");
        item.textContent = text;
        return item;
      });
      suggestions.replaceChildren(...items);
      suggestions.hidden = items.length === 0;
      review.hidden = false;
      nextFocus = preview;
      return;
    }

    clearReview();
    if (!response.ok) {
      const messages = {
        400: "사용자 ID와 요청 내용을 확인하세요.",
        401: "프로젝트 토큰을 확인하세요.",
        402: "실행 전에 확보할 크레딧이 부족합니다. 테스트 계정 또는 잔액을 확인하세요.",
        403: "이 사용자 ID로 요청할 권한이 없습니다.",
        404: "사용자 크레딧 계정을 찾을 수 없습니다.",
        409: "검토가 만료되었거나 이미 처리된 요청입니다. 다시 검토해 주세요.",
      };
      status.textContent = messages[response.status] ?? `요청에 실패했습니다. HTTP ${response.status}`;
      return;
    }

    answer.textContent = reviewedPrompt ?? "";
    answer.hidden = false;
    const result = await response.json();
    const content = result.choices?.[0]?.message?.content;
    completionText.textContent = content || "실행 응답에 텍스트가 없습니다.";
    completion.hidden = false;
    status.textContent = "검토한 프롬프트를 실행했습니다.";
    void showSettlement(request);
    nextFocus = completionText;
  } catch {
    status.textContent = "결과를 확인하지 못했습니다. 연결 상태를 확인하세요.";
  } finally {
    busy = false;
    updateControls();
    nextFocus?.focus();
  }
}

byId("load-example").addEventListener("click", () => {
  if (!guidance.hidden) {
    clearGuidance();
    status.textContent = "예시를 불러왔습니다. 요청을 검토해 주세요.";
  }
  const example = "Spring WebFlux SSE 스트리밍 중 클라이언트가 브라우저 창을 닫으면 간헐적으로 Redis 잔액 환불이 두 번 실행되어 잔액이 증가합니다. AtomicBoolean과 Lua Script를 비교하고 원인과 해결 코드를 알려주세요.";
  if (pending) {
    returnToDraft("이전 검토를 취소하고 예시를 불러왔습니다.", example);
    return;
  }
  byId("prompt").value = example;
  byId("prompt").focus();
});

form.addEventListener("submit", (event) => {
  event.preventDefault();
  if (busy || pending) return;
  if (!globalThis.crypto?.randomUUID) {
    status.textContent = "HTTPS 또는 localhost에서 페이지를 열어 주세요.";
    return;
  }
  const model = byId("model").value.trim();
  const prompt = byId("prompt").value;
  if (!model || !prompt.trim()) {
    status.textContent = "모델과 메시지를 입력하세요.";
    return;
  }
  if (prompt.length > byId("prompt").maxLength) {
    status.textContent = "메시지를 8,192자 이하로 줄여 주세요.";
    return;
  }
  clearResult();
  void execute({
    id: crypto.randomUUID(),
    user: byId("user").value.trim(),
    token: byId("token").value.trim(),
    body: JSON.stringify({
      model,
      messages: [{ role: "user", content: prompt }],
      max_tokens: 800,
      stream: false,
      cache: false,
    }),
  }, null, true);
});

byId("approve").addEventListener("click", () => {
  if (pending && !byId("approve").disabled) void execute(pending.request, pending.approvalId);
});

function returnToDraft(message, replacement) {
  if (busy || !pending) return;
  if (replacement !== undefined) byId("prompt").value = replacement;
  clearReview();
  updateControls();
  status.textContent = message;
  byId("prompt").focus();
}

byId("edit-masked").addEventListener("click", () => {
  for (const { mode, replacement } of choices.values()) {
    if (mode.value === "replace" && !replacement.value.trim()) {
      status.textContent = "대체 정보를 입력하거나 다른 처리 방식을 선택하세요.";
      replacement.focus();
      return;
    }
  }
  returnToDraft("선택한 내용을 편집창에 넣었습니다. 메시지를 확인한 뒤 다시 보내세요.", chosenText(false));
});
byId("edit").addEventListener("click", () => returnToDraft("메시지를 수정한 뒤 다시 보내세요."));
byId("prompt").addEventListener("input", () => returnToDraft("메시지가 변경되어 이전 검토를 취소했습니다. 다시 검토해 주세요."));
byId("prompt").addEventListener("input", event => {
  for (const button of guideOptions.children) {
    const [label, example] = button.children;
    button.disabled = event.target.value.includes(label.textContent + ": " + example.textContent);
  }
});
