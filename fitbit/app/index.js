import document from "document";
import { me } from "appbit";
import { HeartRateSensor } from "heart-rate";
import { peerSocket } from "messaging";

const rate = document.getElementById("rate");
const status = document.getElementById("status");
const action = document.getElementById("action");
let sensor;
let sentAt = 0;
let lastTimestamp = null;
let lastReading = 0;
let sensorEpoch = null;
let lastAck = 0;
let session = 0;

function stop(message) {
  if (sensor) sensor.stop();
  sensor = null;
  lastReading = 0;
  sensorEpoch = null;
  lastAck = 0;
  sentAt = 0;
  lastTimestamp = null;
  session++;
  me.appTimeoutEnabled = true;
  rate.text = "—";
  status.text = message;
  action.text = "Start sharing";
}

function start() {
  if (!HeartRateSensor || !me.permissions.granted("access_heart_rate")) {
    stop("Allow heart rate in Fitbit");
    return;
  }
  try {
    const current = new HeartRateSensor({ frequency: 1 });
    sensor = current;
    current.onerror = () => {
      if (sensor === current) stop("Sensor unavailable");
    };
    current.onreading = () => {
      if (sensor !== current || typeof current.timestamp !== "number" || current.timestamp === lastTimestamp) return;
      const now = Date.now();
      // Sensor timestamps count from an unspecified origin. Warm up on the
      // first reading (also after a sensor clock reset) and retain the earliest
      // epoch offset seen so a delayed callback does not re-date a sample.
      const offset = now - current.timestamp;
      const warming = lastTimestamp === null || current.timestamp < lastTimestamp;
      sensorEpoch = warming ? offset : Math.min(sensorEpoch, offset);
      lastTimestamp = current.timestamp;
      if (warming) return;
      const measuredAt = Math.floor(sensorEpoch + current.timestamp);
      if (now - measuredAt > 3000) return;
      const bpm = current.heartRate;
      if (typeof bpm !== "number" || Math.floor(bpm) !== bpm || bpm < 20 || bpm > 250) return;
      lastReading = measuredAt;
      rate.text = String(bpm);
      if (peerSocket.readyState !== peerSocket.OPEN) {
        status.text = "Open Fitbit on phone";
        return;
      }
      if (now - sentAt < 3000 || peerSocket.bufferedAmount > 0) return;
      try {
        peerSocket.send({ bpm, measuredAt, session });
        if (!lastAck || now - lastAck > 10000) status.text = "Waiting for relay…";
        sentAt = now;
      } catch (_) {
        status.text = "Phone disconnected";
      }
    };
    current.start();
    me.appTimeoutEnabled = false;
    status.text = "Finding your pulse…";
    action.text = "Stop sharing";
  } catch (_) {
    stop("Sensor unavailable");
  }
}

document.getElementById("toggle").onclick = () => {
  if (sensor) stop("Sharing stopped");
  else start();
};
const labels = {
  live: "Relay connected",
  config: "Set up in Fitbit app",
  denied: "Check write token",
  offline: "Relay unreachable",
  rejected: "Relay rejected sample",
  stalled: "Reopen Fitbit on phone"
};
peerSocket.onmessage = event => {
  const data = event.data;
  if (sensor && data && data.session === session && data.measuredAt >= Date.now() - 10000 &&
      data.measuredAt >= lastAck && labels[data.status]) {
    lastAck = data.measuredAt;
    status.text = labels[data.status];
  }
};
peerSocket.onclose = () => {
  lastAck = 0;
  if (sensor) status.text = "Open Fitbit on phone";
};
setInterval(() => {
  if (sensor && lastReading && Date.now() - lastReading > 10000) {
    rate.text = "—";
    status.text = "Finding your pulse…";
  }
}, 3000);
me.onunload = () => { if (sensor) sensor.stop(); };
