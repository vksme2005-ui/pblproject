import { ok, strictEqual } from "node:assert/strict";
import { createMachineRecognitionHandler } from "../../../backend/supabase/functions/machine-recognition/handler.ts";
import { withHandler } from "../../../backend/supabase/functions/_shared/http.ts";
import { jsonRes, SUPABASE_URL, ANON, SERVICE, USER_ID, USER_JWT } from "./fake_backend.ts";

const SESSION = "dddddddd-1111-4111-8111-111111111111";
const ASSET = "aaaaaaaa-1111-4111-8111-111111111111";
const BOB = "22222222-2222-4222-8222-222222222222";

type Mode = "success" | "groq_failure" | "invalid";

function field(value: string | null, source: "ocr" | "vision" | "ocr_vision" | "none" = value ? "vision" : "none", evidence: string | null = value ? "visible label" : null) {
  return { value, confidence: value ? 0.91 : null, source, evidence, uncertainty: null };
}

function validResult(unknown = false) {
  return {
    schema: "twinview.machine-recognition.v1",
    unknown_machine: unknown,
    confidence: unknown ? 0.12 : 0.88,
    fields: {
      machine_category: field(unknown ? null : "pump", unknown ? "none" : "vision", unknown ? null : "pump housing and inlet/outlet"),
      machine_type: field(unknown ? null : "Centrifugal pump", unknown ? "none" : "vision", unknown ? null : "impeller housing"),
      manufacturer: field(null),
      brand: field(null),
      model_number: field(unknown ? null : "AB-123", unknown ? "none" : "ocr", unknown ? null : "Model: AB-123"),
      serial_number: field(unknown ? null : "SN-77", unknown ? "none" : "ocr", unknown ? null : "Serial: SN-77"),
      designation: field(unknown ? null : "Cooling water pump P-4", unknown ? "none" : "ocr", unknown ? null : "Pump P-4"),
      industrial_application: field(unknown ? null : "Cooling water circulation", unknown ? "none" : "vision", unknown ? null : "Pipe-connected pump in a cooling loop"),
    },
    visible_components: unknown ? [] : [field("motor", "vision", "electric motor mounted behind pump")],
    technical_specifications: unknown ? [] : [{ name: "Rated power", value: "7.5", unit: "kW", confidence: 0.94, source: "ocr", evidence: "7.5 kW", uncertainty: null }],
    uncertainty: unknown ? ["The photo does not show enough distinguishing details."] : [],
  };
}

function setup(options: { mode?: Mode; ownerId?: string; images?: Record<string, unknown>[]; ocrText?: string; unknown?: boolean } = {}) {
  let mode = options.mode ?? "success";
  const ownerId = options.ownerId ?? USER_ID;
  const session = {
    id: SESSION,
    owner_id: ownerId,
    status: "draft",
    ocr_results: {},
    recognition_result: null as Record<string, unknown> | null,
    recognition_attempts: 0,
    confirmed_asset_id: null as string | null,
  };
  const images = options.images ?? [
    { id: "image-machine", kind: "full_machine", original_path: `${ownerId}/${SESSION}/c1/original.jpg`, processed_path: `${ownerId}/${SESSION}/c1/processed.jpg`, mime_type: "image/jpeg", ocr: null },
  ];
  if (options.ocrText) {
    const nameplate = images.find((image) => image.kind === "nameplate");
    if (nameplate) nameplate.ocr = { blocks: [{ lines: [{ text: options.ocrText }] }] };
  }

  const calls: Array<{ method: string; url: URL; headers: Headers; body: unknown }> = [];
  let rpcCalls = 0;
  const assetRow = {
    id: ASSET, owner_id: USER_ID, name: "Cooling water pump P-4", category: "pump", manufacturer: null,
    model_number: "AB-123", serial_number: "SN-77", location: null, installation_date: null,
    status: "active", criticality: "medium", specifications: { "Rated power": "7.5 kW" }, notes: null,
    primary_image_path: null, created_at: "2026-12-11T00:00:00Z", updated_at: "2026-12-11T00:00:00Z",
  };
  const fetcher: typeof fetch = async (input, init) => {
    const url = new URL(typeof input === "string" ? input : input instanceof URL ? input.href : input.url);
    const headers = new Headers(init?.headers);
    let body: unknown = undefined;
    if (typeof init?.body === "string") {
      try { body = JSON.parse(init.body); } catch { body = init.body; }
    }
    calls.push({ method: init?.method ?? "GET", url, headers, body });

    if (url.hostname === "api.groq.com") {
      if (mode === "groq_failure") return jsonRes({ error: { message: "offline" } }, 503);
      if (mode === "invalid") return jsonRes({ choices: [{ message: { content: "not json" } }], usage: {} });
      const payload = options.unknown ? validResult(true) : validResult(false);
      const completion = { choices: [{ message: { content: JSON.stringify(payload) } }], usage: { prompt_tokens: 300, completion_tokens: 120 } };
      return jsonRes(completion);
    }
    if (url.hostname !== new URL(SUPABASE_URL).hostname) return jsonRes({ message: "unknown host" }, 404);
    if (url.pathname === "/auth/v1/user") {
      return headers.get("authorization") === `Bearer ${USER_JWT}` ? jsonRes({ id: USER_ID }) : jsonRes({ msg: "bad jwt" }, 401);
    }
    if (url.pathname === "/rest/v1/ai_usage" && init?.method === "HEAD") {
      return new Response(null, { status: 200, headers: { "content-range": "0-0/0" } });
    }
    if (url.pathname === "/rest/v1/recognition_sessions" && init?.method === "GET") {
      return session.owner_id === USER_ID && url.searchParams.get("id") === `eq.${SESSION}` && url.searchParams.get("owner_id") === `eq.${USER_ID}`
        ? jsonRes([session])
        : jsonRes([]);
    }
    if (url.pathname === "/rest/v1/recognition_sessions" && init?.method === "PATCH") {
      Object.assign(session, body);
      return jsonRes([session]);
    }
    if (url.pathname === "/rest/v1/recognition_images") return jsonRes(images);
    if (url.pathname === "/rest/v1/asset_categories") return jsonRes([{ slug: "pump", label: "Pump" }]);
    if (url.pathname === "/rest/v1/ai_usage" && init?.method === "POST") return jsonRes([], 201);
    if (url.pathname === "/rest/v1/rpc/confirm_recognition_asset" && init?.method === "POST") {
      rpcCalls++;
      if ((body as { p_owner_id?: string }).p_owner_id !== USER_ID) return jsonRes({ code: "42501", message: "forbidden" }, 403);
      return jsonRes({ asset: assetRow, created: rpcCalls === 1, session_id: SESSION });
    }
    if (url.pathname === "/rest/v1/assets" && (init?.method ?? "GET") === "GET") return jsonRes([assetRow]);
    if (url.pathname.startsWith("/storage/v1/object/recognition-images/") && init?.method === "GET") {
      const bytes = new TextEncoder().encode("processed-image-bytes");
      return new Response(bytes, { status: 200, headers: { "content-type": "image/jpeg", "content-length": String(bytes.length) } });
    }
    return jsonRes({ message: `no route for ${init?.method ?? "GET"} ${url.pathname}` }, 404);
  };
  const env = (name: string) => ({
    GROQ_API_KEY: "server-only-test-key",
    GROQ_VISION_MODEL: "qwen/qwen3.8-27b",
  } as Record<string, string>)[name];
  const handler = withHandler(["POST"], createMachineRecognitionHandler({
    supabase: { url: SUPABASE_URL, anonKey: ANON, serviceRoleKey: SERVICE }, env, fetch: fetcher, dailyLimit: 100,
  }));
  return { handler, fetcher, calls, getSession: () => session, rpcCalls: () => rpcCalls, setMode: (next: Mode) => { mode = next; } };
}

Deno.test("machine-recognition: clear machine image identifies and persists structured result", async () => {
  const s = setup();
  const response = await s.handler(post({ action: "identify", session_id: SESSION }));
  strictEqual(response.status, 200);
  const { data } = await response.json();
  strictEqual(data.result.fields.machine_type.value, "Centrifugal pump");
  strictEqual(data.result.fields.machine_type.source, "vision");
  strictEqual(data.result.confidence, 0.88);
  strictEqual(s.getSession().status, "analysed");
  ok(s.getSession().recognition_result);
  const groq = s.calls.find((c) => c.url.hostname === "api.groq.com")!;
  strictEqual(groq.headers.get("authorization"), "Bearer server-only-test-key");
  const parts = (groq.body as { messages: Array<{ content: Array<{ type: string; image_url?: { url: string } }> }> }).messages[0].content;
  strictEqual(parts.filter((p) => p.type === "image_url").length, 1);
  ok(parts[1].image_url?.url.startsWith("data:image/jpeg;base64,"));
  ok(s.calls.some((c) => c.url.pathname === "/rest/v1/ai_usage" && c.method === "POST"));
});

Deno.test("machine-recognition: nameplate OCR is passed as context and OCR provenance is checked", async () => {
  const ownerId = USER_ID;
  const s = setup({
    ocrText: "Model: AB-123 Serial: SN-77 7.5 kW",
    images: [
      { id: "machine", kind: "full_machine", original_path: `${ownerId}/${SESSION}/c1/original.jpg`, processed_path: `${ownerId}/${SESSION}/c1/processed.jpg`, mime_type: "image/jpeg", ocr: null },
      { id: "plate", kind: "nameplate", original_path: `${ownerId}/${SESSION}/c2/original.jpg`, processed_path: `${ownerId}/${SESSION}/c2/processed.jpg`, mime_type: "image/jpeg", ocr: null },
    ],
  });
  const response = await s.handler(post({ action: "identify", session_id: SESSION }));
  strictEqual(response.status, 200);
  const { data } = await response.json();
  strictEqual(data.result.fields.model_number.value, "AB-123");
  strictEqual(data.result.fields.model_number.source, "ocr");
  const groqBody = s.calls.find((c) => c.url.hostname === "api.groq.com")!.body as { messages: Array<{ content: Array<{ text?: string }> }> };
  ok(groqBody.messages[0].content[0].text?.includes("Model: AB-123 Serial: SN-77 7.5 kW"));
  strictEqual(groqBody.messages[0].content.filter((part) => part.text === undefined).length, 2);
});

Deno.test("machine-recognition: unreadable nameplate stays explicit instead of inventing plate values", async () => {
  const s = setup({ unknown: true,
    images: [{ id: "plate", kind: "nameplate", original_path: `${USER_ID}/${SESSION}/c1/original.jpg`, processed_path: null, mime_type: "image/jpeg", ocr: { blocks: [] } }],
  });
  const response = await s.handler(post({ action: "identify", session_id: SESSION }));
  strictEqual(response.status, 200);
  const { data } = await response.json();
  strictEqual(data.result.unknown_machine, true);
  strictEqual(data.result.fields.serial_number.value, null);
  const body = s.calls.find((c) => c.url.hostname === "api.groq.com")!.body as { messages: Array<{ content: Array<{ text?: string }> }> };
  ok(body.messages[0].content[0].text?.includes("No readable nameplate text was extracted."));
});

Deno.test("machine-recognition: unknown machine is represented without invented model or serial", async () => {
  const s = setup({ unknown: true });
  const response = await s.handler(post({ action: "identify", session_id: SESSION }));
  strictEqual(response.status, 200);
  const { data } = await response.json();
  strictEqual(data.result.unknown_machine, true);
  strictEqual(data.result.fields.model_number.value, null);
  strictEqual(data.result.fields.serial_number.value, null);
  strictEqual(data.result.fields.model_number.source, "none");
});

Deno.test("machine-recognition: Groq failure persists a retryable error and retry succeeds", async () => {
  const s = setup({ mode: "groq_failure" });
  const failed = await s.handler(post({ action: "identify", session_id: SESSION }));
  strictEqual(failed.status, 502);
  const failure = await failed.json();
  strictEqual(failure.error.code, "provider_unavailable");
  strictEqual(s.getSession().status, "draft");
  strictEqual(s.getSession().recognition_error, "provider_unavailable");
  s.setMode("success");
  const retried = await s.handler(post({ action: "identify", session_id: SESSION }));
  strictEqual(retried.status, 200);
  strictEqual(s.getSession().status, "analysed");
  strictEqual(s.getSession().recognition_attempts, 2);
});

Deno.test("machine-recognition: malformed model output is rejected and saved as an error", async () => {
  const s = setup({ mode: "invalid" });
  const response = await s.handler(post({ action: "identify", session_id: SESSION }));
  strictEqual(response.status, 502);
  strictEqual((await response.json()).error.code, "invalid_ai_response");
  strictEqual(s.getSession().status, "draft");
  strictEqual(s.getSession().recognition_error, "invalid_ai_response");
});

Deno.test("machine-recognition: confirmation is idempotent and returns the saved asset", async () => {
  const s = setup();
  const identified = await s.handler(post({ action: "identify", session_id: SESSION }));
  strictEqual(identified.status, 200);
  const asset = {
    name: "Cooling water pump P-4", category: "pump", manufacturer: null, model_number: "AB-123", serial_number: "SN-77",
    location: null, installation_date: null, status: "active", criticality: "medium", specifications: { "Rated power": "7.5 kW" }, notes: null,
  };
  const first = await s.handler(post({ action: "confirm", session_id: SESSION, asset }));
  const second = await s.handler(post({ action: "confirm", session_id: SESSION, asset }));
  strictEqual(first.status, 201);
  strictEqual(second.status, 200);
  const firstBody = await first.json();
  const secondBody = await second.json();
  strictEqual(firstBody.data.asset.id, secondBody.data.asset.id);
  strictEqual(firstBody.data.created, true);
  strictEqual(secondBody.data.created, false);
  strictEqual(s.rpcCalls(), 2);
  const rpc = s.calls.find((c) => c.url.pathname === "/rest/v1/rpc/confirm_recognition_asset")!;
  strictEqual(rpc.headers.get("authorization"), `Bearer ${SERVICE}`);
  strictEqual((rpc.body as { p_owner_id: string }).p_owner_id, USER_ID);
  const retrieved = await s.fetcher(`${SUPABASE_URL}/rest/v1/assets?id=eq.${ASSET}`, {
    headers: { apikey: ANON, authorization: `Bearer ${USER_JWT}` },
  });
  strictEqual((await retrieved.json())[0].id, ASSET);
});

Deno.test("machine-recognition: unauthorized and cross-owner sessions cannot reach photos or Groq", async () => {
  const unauthenticated = setup();
  const noToken = await unauthenticated.handler(new Request("https://fn.test/machine-recognition", {
    method: "POST", headers: { "content-type": "application/json" }, body: JSON.stringify({ action: "identify", session_id: SESSION }),
  }));
  strictEqual(noToken.status, 401);
  strictEqual(unauthenticated.calls.filter((c) => c.url.hostname === "api.groq.com").length, 0);

  const otherOwner = setup({ ownerId: BOB });
  const hidden = await otherOwner.handler(post({ action: "identify", session_id: SESSION }));
  strictEqual(hidden.status, 404);
  strictEqual(otherOwner.calls.filter((c) => c.url.pathname.startsWith("/storage/") || c.url.hostname === "api.groq.com").length, 0);
});

function post(body: unknown, token = USER_JWT) {
  return new Request("https://fn.test/machine-recognition", {
    method: "POST",
    headers: { "content-type": "application/json", authorization: `Bearer ${token}` },
    body: JSON.stringify(body),
  });
}
