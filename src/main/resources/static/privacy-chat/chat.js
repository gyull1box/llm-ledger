"use strict";

const byId = (id) => document.getElementById(id);
const form = byId("chat");
const fields = [...form.querySelectorAll("input, textarea")];
const status = byId("status");
const review = byId("review");
const preview = byId("preview");
const suggestions = byId("suggestions");
const answer = byId("answer");
let pending = null;
let busy = false;

function updateControls() {
  for (const field of fields) {
    field.disabled = busy || pending !== null;
  }
  byId("send").disabled = busy || pending !== null;
  for (const id of ["approve", "edit", "cancel"]) {
    byId(id).disabled = busy;
  }
}

function clearReview() {
  pending = null;
  review.hidden = true;
  preview.textContent = "";
  suggestions.replaceChildren();
}

async function execute(request, approvalId) {
  busy = true;
  updateControls();
  status.textContent = approvalId ? "가명으로 처리하고 있습니다." : "요청을 확인하고 있습니다.";
  let nextFocus;
  try {
    const headers = new Headers({
      "Content-Type": "application/json",
      "Accept": "application/json",
      "X-User-Id": request.user,
      "Idempotency-Key": request.id,
    });
    if (request.token) headers.set("Authorization", "Bearer " + request.token);
    if (approvalId) headers.set("X-Privacy-Approval", approvalId);
    const response = await fetch("../../v1/chat/completions", {
      method: "POST",
      headers,
      body: request.body,
      cache: "no-store",
      redirect: "error",
    });

    if (response.status === 428) {
      const data = await response.json();
      pending = { request, approvalId: data.review.approvalId };
      status.textContent = data.message;
      preview.textContent = data.review.maskedInput.messages.map((message) => message.content).join("\n\n");
      const items = data.review.suggestions.map((text) => {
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
        402: "크레딧이 부족합니다.",
        403: "이 사용자 ID로 요청할 권한이 없습니다.",
        404: "사용자 크레딧 계정을 찾을 수 없습니다.",
        409: "이 요청은 이미 처리 중이거나 처리되었습니다.",
      };
      status.textContent = messages[response.status] ?? `요청에 실패했습니다. HTTP ${response.status}`;
      return;
    }

    const data = await response.json();
    answer.textContent = data.choices[0].message.content;
    answer.hidden = false;
    status.textContent = "처리가 완료되었습니다.";
    nextFocus = answer;
  } catch {
    status.textContent = "결과를 확인하지 못했습니다. 연결 상태를 확인하세요.";
  } finally {
    busy = false;
    updateControls();
    nextFocus?.focus();
  }
}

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
  answer.hidden = true;
  answer.textContent = "";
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
  });
});

byId("approve").addEventListener("click", () => {
  if (!busy && pending) void execute(pending.request, pending.approvalId);
});

function returnToDraft(message) {
  if (busy || !pending) return;
  clearReview();
  updateControls();
  status.textContent = message;
  byId("prompt").focus();
}

byId("edit").addEventListener("click", () => returnToDraft("메시지를 수정한 뒤 다시 보내세요."));
byId("cancel").addEventListener("click", () => returnToDraft("모델 호출을 취소했습니다."));
