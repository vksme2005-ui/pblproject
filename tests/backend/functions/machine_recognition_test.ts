import { ok, strictEqual } from "node:assert/strict";
import { createMachineRecognitionHandler } from "../../../backend/supabase/functions/machine-recognition/handler.ts";
import { withHandler } from "../../../backend/supabase/functions/_shared/http.ts";
import { jsonRes, SUPABASE_URL, ANON, SERVICE, USER_ID, USER_JWT } from "./fake_backend.ts";

const SESSION = "dddddddd-1111-4111-8111-111111111111";
const SECOND_SESSION = "eeeeeeee-2222-4222-8222-222222222222";
const ASSET = "aaaaaaaa-1111-4111-8111-111111111111";
const BOB = "22222222-2222-4222-8222-222222222222";

type Mode = "success" | "groq_failure" | "invalid";

function field(value: string | null, source: "ocr" | "vision" | "ocr_vision" | "none" = value ? "vision" : "none", evidence: string | null = value ? "visible label" : null) {
  return { value, confidence: value ? 0.91 : null, source, evidence, uncertainty: null };
}

function validResult(unknown = false) {
  return {
    schema: "twinview.machine-recognition.v2",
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
    visual_description: field(unknown ? null : "Compact pump driven by an electric motor.", unknown ? "none" : "vision", unknown ? null : "motor coupled to pump housing"),
    visible_components: unknown ? [] : [field("motor", "vision", "electric motor mounted behind pump")],
    visible_damage: unknown ? [] : [field("paint abrasion near base", "vision", "scraped coating visible on base")],
    technical_specifications: unknown ? [] : [{ name: "Rated power", value: "7.5", unit: "kW", confidence: 0.94, source: "ocr", evidence: "7.5 kW", uncertainty: null }],
    industrial_intelligence: {
      overview: unknown ? null : "A centrifugal pump transfers fluid by rotating an impeller.",
      operating_principle: unknown ? null : "Rotation imparts velocity to fluid, which is converted to pressure in the casing.",
      typical_applications: unknown ? [] : ["General liquid transfer; verify site-specific service."],
      component_functions: unknown ? [] : [{ component: "motor", function: "Drives the pump through its shaft." }],
      inspection_points: unknown ? [] : ["Check for visible leakage and abnormal vibration during an authorized inspection."],
      maintenance_considerations: unknown ? [] : ["Follow the manufacturer service intervals and site isolation procedures."],
      scope_notice: "General only.",
    },
    uncertainty: unknown ? ["The photo does not show enough distinguishing details."] : [],
  };
}

function validVisualAssessment(unknown = false) {
  return {
    schema: "twinview.visual-assessment.v1",
    unknown_machine: unknown,
    machine_category: field(unknown ? null : "pump", unknown ? "none" : "vision", unknown ? null : "pump casing and inlet/outlet geometry"),
    machine_type: field(unknown ? null : "Centrifugal pump", unknown ? "none" : "vision", unknown ? null : "visible volute casing"),
    visual_description: field(unknown ? null : "Compact pump coupled to an electric motor.", unknown ? "none" : "vision", unknown ? null : "motor mounted behind a volute-shaped casing"),
    visible_components: unknown ? [] : [field("motor", "vision", "electric motor mounted behind pump")],
    visible_damage: [],
    uncertainty: [],
  };
}

function setup(options: { mode?: Mode; ownerId?: string; sessionId?: string; images?: Record<string, unknown>[]; ocrText?: string; unknown?: boolean } = {}) {
  let mode = options.mode ?? "success";
  const ownerId = options.ownerId ?? USER_ID;
  const sessionId = options.sessionId ?? SESSION;
  const session = {
    id: sessionId,
    owner_id: ownerId,
    status: "draft",
    ocr_results: {},
    recognition_result: null as Record<string, unknown> | null,
    recognition_attempts: 0,
    recognition_error: null as string | null,
    confirmed_asset_id: null as string | null,
  };
  let images = (options.images ?? [
    { id: "image-machine", client_capture_id: "c1", kind: "full_machine", original_path: `${ownerId}/${sessionId}/c1/original.jpg`, processed_path: `${ownerId}/${sessionId}/c1/processed.jpg`, mime_type: "image/jpeg", sha256: "original-sha", ocr: null },
  ]).map((image, i) => ({ client_capture_id: `capture-${i}`, sha256: `sha-${i}`, ...image })) as Record<string, unknown>[];
  if (options.ocrText) {
    const nameplate = images.find((image) => image.kind === "nameplate");
    if (nameplate) nameplate.ocr = { blocks: [{ lines: [{ text: options.ocrText }] }] };
  }

  const calls: Array<{ method: string; url: URL; headers: Headers; body: unknown }> = [];
  let modelResult = validResult(options.unknown ?? false);
  let rpcCalls = 0;
  const assetRow = {
    id: ASSET, owner_id: USER_ID, name: "Cooling water pump P-4", category: "pump", manufacturer: null,
    model_number: "AB-123", serial_number: "SN-77", location: null, installation_date: null,
    status: "active", criticality: "medium", specifications: { "Rated power": "7.5 kW" }, notes: null,
    primary_image_path: null, created_at: "2026-12-11T00:00:00Z", updated_at: "2026-12-11T00:00:00Z",
  };
  // deno-lint-ignore require-await -- mocked fetch uses the native Promise<Response> signature.
  const fetcher: typeof fetch = async (input, init) => {
    const url = new URL(typeof input === "string" ? input : input instanceof URL ? input.href : input.url);
    const headers = new Headers(init?.headers);
    let body: unknown = undefined;
    if (typeof init?.body === "string") {
      try { body = JSON.parse(init.body); } catch { body = init.body; }
    }
    calls.push({ method: init?.method ?? "GET", url, headers, body });

    if (url.hostname === "api.groq.com") {
      if (mode === "groq_failure") return jsonRes({ error: { message: "offline", code: "rate_limit_exceeded", type: "rate_limit_error" } }, 503);
      if (mode === "invalid") return jsonRes({ choices: [{ message: { content: "not json" } }], usage: {} });
      const requestContent = (body as { messages?: Array<{ content?: Array<{ text?: string }> }> }).messages?.[0]?.content ?? [];
      const visualOnly = requestContent[0]?.text?.includes("VISUAL-ONLY PASS") === true;
      const payload = visualOnly ? validVisualAssessment(options.unknown ?? false) : modelResult;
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
      return session.owner_id === USER_ID && url.searchParams.get("id") === `eq.${sessionId}` && url.searchParams.get("owner_id") === `eq.${USER_ID}`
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
  return {
    handler, fetcher, calls, getSession: () => session, rpcCalls: () => rpcCalls,
    setMode: (next: Mode) => { mode = next; },
    setImages: (next: Record<string, unknown>[]) => { images = next.map((image, i) => ({ client_capture_id: `capture-${i}`, sha256: `sha-${i}`, ...image })); },
    setModelResult: (next: Record<string, unknown>) => { modelResult = next; },
  };
}

Deno.test("machine-recognition: clear machine image identifies and persists structured result", async () => {
  const s = setup();
  const response = await s.handler(post({ action: "identify", session_id: SESSION }));
  strictEqual(response.status, 200);
  const { data } = await response.json();
  strictEqual(data.result.fields.machine_type.value, "Centrifugal pump");
  strictEqual(data.result.fields.machine_type.source, "vision");
  strictEqual(data.result.visual_description.value, "Compact pump driven by an electric motor.");
  strictEqual(data.result.visual_description.source, "vision");
  strictEqual(data.result.visual_assessment.schema, "twinview.visual-assessment.v1");
  strictEqual(data.result.fields.machine_type.verification_status, "visual_estimate_unverified");
  strictEqual(data.result.fields.model_number.verification_status, "ocr_unverified");
  strictEqual(data.result.industrial_intelligence.source, "general_knowledge");
  strictEqual(data.result.industrial_intelligence.component_functions[0].component, "motor");
  ok(data.result.industrial_intelligence.scope_notice.includes("not verified for this specific asset"));
  ok(data.result.input_fingerprint);
  strictEqual(data.result.visible_damage[0].value, "paint abrasion near base");
  strictEqual(data.result.visible_damage[0].source, "vision");
  strictEqual(data.result.confidence, 0.88);
  strictEqual(s.getSession().status, "analysed");
  ok(s.getSession().recognition_result);
  const groq = s.calls.find((c) => c.url.hostname === "api.groq.com")!;
  strictEqual(groq.headers.get("authorization"), "Bearer server-only-test-key");
  const parts = (groq.body as { messages: Array<{ content: Array<{ type: string; image_url?: { url: string } }> }> }).messages[0].content;
  strictEqual(parts.filter((p) => p.type === "image_url").length, 2);
  ok(parts[2].image_url?.url.startsWith("data:image/jpeg;base64,"));
  const storagePaths = s.calls.filter((c) => c.url.pathname.startsWith("/storage/v1/object/recognition-images/")).map((c) => c.url.pathname);
  ok(storagePaths.some((path) => path.endsWith("/original.jpg")));
  ok(storagePaths.some((path) => path.endsWith("/processed.jpg")));
  const groqCalls = s.calls.filter((c) => c.url.hostname === "api.groq.com");
  strictEqual(groqCalls.length, 2);
  const formats = groqCalls.map((call) => (call.body as { response_format: { type: string; json_schema: { strict: boolean; name: string } } }).response_format);
  strictEqual(formats[0].type, "json_schema");
  strictEqual(formats[0].json_schema.strict, true);
  strictEqual(formats[0].json_schema.name, "twinview_visual_assessment_v1");
  strictEqual(formats[1].json_schema.name, "twinview_machine_recognition_v2");
  const visualPrompt = (groqCalls[0].body as { messages: Array<{ content: Array<{ text?: string }> }> }).messages[0].content[0].text ?? "";
  const fusedPrompt = (groqCalls[1].body as { messages: Array<{ content: Array<{ text?: string }> }> }).messages[0].content[0].text ?? "";
  ok(visualPrompt.includes("VISUAL-ONLY PASS"));
  ok(!visualPrompt.includes("OCR nameplate context"));
  ok(fusedPrompt.includes("Independent visual-only assessment"));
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
  strictEqual(groqBody.messages[0].content.filter((part) => part.type === "image_url").length, 3);
});

Deno.test("machine-recognition: input fingerprint invalidates an analysed session when image or OCR changes", async () => {
  const s = setup();
  const first = await s.handler(post({ action: "identify", session_id: SESSION }));
  strictEqual(first.status, 200);
  const firstData = await first.json();
  strictEqual(firstData.data.cached, false);
  const firstFingerprint = s.getSession().recognition_result?.input_fingerprint;

  s.setImages([
    { id: "image-machine", client_capture_id: "c1", kind: "full_machine", original_path: `${USER_ID}/${SESSION}/c1/original.jpg`, processed_path: `${USER_ID}/${SESSION}/c1/processed.jpg`, mime_type: "image/jpeg", sha256: "original-sha-updated", ocr: { blocks: [{ lines: [{ text: "Model: GREEN-22" }] }] } },
  ]);
  s.setModelResult({ ...validResult(), fields: { ...validResult().fields, model_number: field("GREEN-22", "ocr", "Model: GREEN-22") } });
  const second = await s.handler(post({ action: "identify", session_id: SESSION }));
  strictEqual(second.status, 200);
  const secondData = await second.json();
  strictEqual(secondData.data.cached, false);
  strictEqual(secondData.data.result.fields.model_number.value, "GREEN-22");
  ok(s.getSession().recognition_result?.input_fingerprint !== firstFingerprint);
  strictEqual(s.calls.filter((c) => c.url.hostname === "api.groq.com").length, 4);
});

Deno.test("machine-recognition: two consecutive sessions keep their own images and OCR context", async () => {
  const one = setup({ sessionId: SESSION, ocrText: "Model: RED-10", images: [
    { id: "red", client_capture_id: "r1", kind: "full_machine", original_path: `${USER_ID}/${SESSION}/r1/original.jpg`, processed_path: `${USER_ID}/${SESSION}/r1/processed.jpg`, mime_type: "image/jpeg", sha256: "red-hash", ocr: { lines: [{ text: "Model: RED-10" }] } },
  ] });
  const two = setup({ sessionId: SECOND_SESSION, ocrText: "Model: GREEN-22", images: [
    { id: "green", client_capture_id: "g1", kind: "full_machine", original_path: `${USER_ID}/${SECOND_SESSION}/g1/original.jpg`, processed_path: `${USER_ID}/${SECOND_SESSION}/g1/processed.jpg`, mime_type: "image/jpeg", sha256: "green-hash", ocr: { lines: [{ text: "Model: GREEN-22" }] } },
  ] });
  strictEqual((await one.handler(post({ action: "identify", session_id: SESSION }))).status, 200);
  strictEqual((await two.handler(post({ action: "identify", session_id: SECOND_SESSION }))).status, 200);
  const prompts = (s: ReturnType<typeof setup>) => s.calls.filter((c) => c.url.hostname === "api.groq.com").map((c) => (c.body as { messages: Array<{ content: Array<{ text?: string }> }> }).messages[0].content[0].text ?? "");
  ok(prompts(one).some((text) => text.includes("Model: RED-10")));
  ok(prompts(one).every((text) => !text.includes("GREEN-22")));
  ok(prompts(two).some((text) => text.includes("Model: GREEN-22")));
  ok(prompts(two).every((text) => !text.includes("RED-10")));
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

Deno.test("machine-recognition: model and serial conflicts with labeled OCR are left unknown", async () => {
  const s = setup({
    images: [
      { id: "machine", client_capture_id: "c1", kind: "full_machine", original_path: `${USER_ID}/${SESSION}/c1/original.jpg`, processed_path: `${USER_ID}/${SESSION}/c1/processed.jpg`, mime_type: "image/jpeg", sha256: "machine", ocr: null },
      { id: "plate", client_capture_id: "c2", kind: "nameplate", original_path: `${USER_ID}/${SESSION}/c2/original.jpg`, processed_path: `${USER_ID}/${SESSION}/c2/processed.jpg`, mime_type: "image/jpeg", sha256: "plate", ocr: { blocks: [{ lines: [{ text: "TYPE Y3-112-M4 SERIAL NO: SN-44" }] }] } },
    ],
  });
  const conflicting = validResult();
  conflicting.fields.model_number = field("VISUAL-9", "vision", "visual type marking");
  conflicting.fields.serial_number = field("VISUAL-SN", "vision", "visual serial marking");
  s.setModelResult(conflicting);
  const response = await s.handler(post({ action: "identify", session_id: SESSION }));
  strictEqual(response.status, 200);
  const { data } = await response.json();
  strictEqual(data.result.fields.model_number.value, null);
  strictEqual(data.result.fields.serial_number.value, null);
  strictEqual(data.result.fields.model_number.verification_status, "unknown");
  ok(data.result.fields.model_number.uncertainty.includes("different labeled machine identity"));
});

Deno.test("machine-recognition: Groq failure persists a retryable error and retry succeeds", async () => {
  const s = setup({ mode: "groq_failure" });
  const failed = await s.handler(post({ action: "identify", session_id: SESSION }));
  strictEqual(failed.status, 502);
  const failure = await failed.json();
  strictEqual(failure.error.code, "provider_unavailable");
  strictEqual(failure.error.details.provider_status, 503);
  strictEqual(failure.error.details.provider_code, "rate_limit_exceeded");
  strictEqual(failure.error.details.stage, "visual_assessment");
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
