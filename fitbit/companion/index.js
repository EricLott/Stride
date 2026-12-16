import { peerSocket } from "messaging";
import { settingsStorage } from "settings";

function setting(key) {
  try {
    const value = JSON.parse(settingsStorage.getItem(key));
    return value && typeof value.name === "string" ? value.name.trim() : "";
  } catch (_) {
    return "";
  }
}

function reply(sample, status) {
  if (peerSocket.readyState !== peerSocket.OPEN) return;
  try {
    peerSocket.send({ session: sample.session, measuredAt: sample.measuredAt, status });
  } catch (_) { /* The watch may have disconnected while the relay was responding. */ }
}

let requestId = 0;
let pending = false;
let activeFetches = 0;
peerSocket.onmessage = async event => {
  const sample = event.data;
  if (!sample || !Number.isInteger(sample.bpm) || sample.bpm < 20 || sample.bpm > 250 ||
      !Number.isSafeInteger(sample.measuredAt) || !Number.isInteger(sample.session)) return;
  const age = Date.now() - sample.measuredAt;
  if (age < -5000 || age > 10000 || pending) return;
  const origin = setting("relay").replace(/\/$/, "");
  const token = setting("writeToken");
  if (!/^https:\/\/[A-Za-z0-9.-]+(:[0-9]{1,5})?$/.test(origin) || !token) {
    reply(sample, "config");
    return;
  }
  // SDK 4 companion fetch has no documented cancellation API. Give the
  // next fresh sample another chance while bounding abandoned network calls.
  if (activeFetches >= 2) {
    reply(sample, "stalled");
    return;
  }
  const id = ++requestId;
  activeFetches++;
  pending = true;
  const timeout = setTimeout(() => {
    if (requestId === id) {
      requestId++;
      pending = false;
      reply(sample, "offline");
    }
  }, 8000);
  try {
    const response = await fetch(origin + "/fitbit/heart-rate", {
      method: "POST",
      headers: { "Content-Type": "application/json", "Authorization": "Bearer " + token },
      body: JSON.stringify({ bpm: sample.bpm, measuredAt: sample.measuredAt })
    });
    if (requestId !== id) return;
    const denied = response.status === 401 || response.status === 403;
    reply(sample, response.ok ? "live" : denied ? "denied" : "rejected");
  } catch (_) {
    if (requestId === id) reply(sample, "offline");
  } finally {
    clearTimeout(timeout);
    activeFetches--;
    if (requestId === id) pending = false;
  }
};
