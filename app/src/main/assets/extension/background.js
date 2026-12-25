"use strict";

const NATIVE_APP = "browser";
const FILTER = { urls: ["<all_urls>"] };
const attempts = new Set();
const wait = () => new Promise(resolve => setTimeout(resolve, 300));

// Javob kelmasa 2 soniyadan keyin qayta uriniladi.
function send(message) {
  return Promise.race([
    browser.runtime.sendNativeMessage(NATIVE_APP, message),
    new Promise((_, reject) => setTimeout(() => reject(new Error("timeout")), 2000))
  ]);
}

function askConfig() {
  return send({ type: "getConfig" })
    .then(config => {
      if (!config || !config.proxyType) throw new Error("empty config");
      return config;
    })
    .catch(() => wait().then(askConfig));
}

function toProxyInfo(c) {
  if (c.proxyType === "direct") return { type: "direct" };
  if (c.proxyType === "socks5") {
    const info = { type: "socks", host: c.host, port: c.port, proxyDNS: true };
    if (c.username) {
      info.username = c.username;
      info.password = c.password;
    }
    return info;
  }
  return { type: "http", host: c.host, port: c.port };
}

function seedFrom(text) {
  let hash = 2166136261;
  for (let i = 0; i < text.length; i++) {
    hash = Math.imul(hash ^ text.charCodeAt(i), 16777619);
  }
  return hash >>> 0;
}

function sendReady() {
  send({ type: "ready" }).catch(() => wait().then(sendReady));
}

function start(c) {
  browser.proxy.onRequest.addListener(() => toProxyInfo(c), FILTER);

  browser.webRequest.onAuthRequired.addListener(
    details => {
      if (!details.isProxy || !c.username) return {};
      if (attempts.has(details.requestId)) return { cancel: true };
      attempts.add(details.requestId);
      return { authCredentials: { username: c.username, password: c.password } };
    },
    FILTER,
    ["blocking"]
  );

  const forget = details => attempts.delete(details.requestId);
  browser.webRequest.onCompleted.addListener(forget, FILTER);
  browser.webRequest.onErrorOccurred.addListener(forget, FILTER);

  browser.contentScripts.register({
    matches: ["<all_urls>"],
    js: [
      { code: "var PROFILE_SEED = " + seedFrom(c.profileId) + ";" },
      { file: "content.js" }
    ],
    runAt: "document_start",
    allFrames: true,
    matchAboutBlank: true
  })
    .catch(error => console.error(error))
    .then(sendReady);
}

askConfig().then(start);
