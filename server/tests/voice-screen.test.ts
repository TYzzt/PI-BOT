import test from "node:test";
import assert from "node:assert/strict";
import { randomUUID } from "node:crypto";
import { setImmediate } from "node:timers/promises";
import { VoiceScreen } from "../src/voice-screen.js";

const question = "设置在哪里";
const target = { x: 0.4, y: 0.2, label: "设置" };
const jpeg = "/9j/2Q==";
function fixture() {
  const out: Record<string, any>[] = [];
  const analyses: AbortSignal[] = [];
  const screen = new VoiceScreen(event => out.push(event), async (_, __, signal) => {
    analyses.push(signal);
    return { answer: "右上角", target };
  });
  const share = randomUUID();
  const start = (mode = "guide", follow = false) => screen.receive({ type: "screen.start", share, mode, follow });
  const reply = (type: string, props = {}) => screen.receive({ type: "screen." + type, share, id: out.at(-1)?.id, ...props });
  return { screen, out, analyses, start, reply, share };
}

test("no implicit capture, no action in guide mode, and no cross-share frame reuse", async () => {
  const { screen, out, analyses, start, reply } = fixture();
  assert.ok((await screen.ask({ question })).error);
  start();
  assert.ok((await screen.ask({ question, action: "tap" })).error);
  assert.equal(out.length, 0);
  const pending = screen.ask({ question });
  reply("frame", { jpeg, share: randomUUID() });
  reply("frame", { jpeg, id: randomUUID() });
  assert.equal(analyses.length, 0);
  reply("frame", { jpeg });
  reply("frame", { jpeg });
  await setImmediate();
  assert.equal(analyses.length, 1);
  assert.deepEqual(out.at(-1)?.target, target);
  reply("ack", { status: "marked" });
  assert.equal((await pending).status, "marked");
  reply("changed");
  assert.equal(out.length, 2);
});

test("stopping while analyzing aborts the model and drops late results", async () => {
  const { screen, analyses, out, start, reply } = fixture();
  start("assist");
  const pending = screen.ask({ question, action: "tap" });
  reply("frame", { jpeg });
  reply("stop");
  assert.ok((await pending).error);
  assert.ok(analyses[0].aborted);
  assert.deepEqual(out.map(f => f.type), ["screen.capture", "screen.cancel"]);
  assert.ok((await screen.ask({ question })).error);
});

test("read-only never sends a target and follow cannot dispatch a gesture", async () => {
  const { screen, out, start, reply } = fixture();
  start("observe");
  const pending = screen.ask({ question });
  reply("frame", { jpeg });
  await setImmediate();
  assert.equal(out.at(-1)?.target, null);
  reply("ack", { status: "read" });
  assert.equal((await pending).status, "read");
  reply("changed");
  assert.equal(out.length, 2);
});

test("oversize and malformed frames fail closed before model invocation", async () => {
  for (const data of ["1234", "A".repeat(700004), null, "data:image/jpeg;base64," + jpeg]) {
    const { screen, analyses, start, reply } = fixture();
    start();
    const pending = screen.ask({ question });
    reply("frame", { jpeg: data });
    assert.ok((await pending).error);
    assert.equal(analyses.length, 0);
  }
});

test("follow requires opt-in and an earlier question, is throttled, and stops on disconnect", async t => {
  t.mock.timers.enable({ apis: ["Date"], now: 10000 });
  const { screen, out, start, reply } = fixture();
  start("guide", true);
  reply("changed");
  assert.equal(out.length, 0);
  const pending = screen.ask({ question });
  reply("frame", { jpeg });
  await setImmediate();
  reply("ack", { status: "marked" });
  await pending;
  t.mock.timers.tick(6500);
  reply("changed");
  assert.equal(out.at(-1)?.follow, true);
  reply("frame", { jpeg });
  await setImmediate();
  assert.equal(out.at(-1)?.action, "observe");
  reply("ack", { status: "marked" });
  t.mock.timers.tick(1500);
  reply("changed");
  assert.equal(out.length, 4);
  screen.stop();
  t.mock.timers.tick(6500);
  reply("changed");
  assert.equal(out.length, 4);
});

test("timeouts release the pending capture and never replay uncertain input", async t => {
  t.mock.timers.enable({ apis: ["setTimeout"] });
  const { screen, out, start, reply } = fixture();
  start("assist");
  const result = screen.ask({ question, action: "tap" });
  reply("frame", { jpeg });
  await setImmediate();
  assert.equal(out.at(-1)?.action, "tap");
  t.mock.timers.tick(12001);
  assert.match((await result).error, /超时/);
  reply("ack", { status: "performed" });
  assert.equal(out.at(-1)?.type, "screen.cancel");
  assert.equal(out.filter(f => f.type === "screen.capture").length, 1);
});
