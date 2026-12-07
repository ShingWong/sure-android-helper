// SPDX-License-Identifier: MIT
(function () {
  "use strict";

  const results = {
    started: true,
    cspEvalBlocked: false,
    bridge: false,
    hello: false,
    echo: null,
  };
  window.__sureSmoke = results;

  try {
    // CSP intentionally omits 'unsafe-eval'; this must throw.
    (0, eval)("1 + 1");
  } catch (_error) {
    results.cspEvalBlocked = true;
  }

  const status = document.getElementById("status");
  function setStatus(text) {
    if (status) status.textContent = text;
  }

  const port = window.sureBridge;
  if (!port) {
    document.title = "NO_BRIDGE";
    setStatus("NO_BRIDGE");
    return;
  }

  results.bridge = true;
  port.onmessage = function (event) {
    let message;
    try {
      message = JSON.parse(event.data);
    } catch (_error) {
      return;
    }
    if (message.id === 1 && message.ok) {
      results.hello = true;
      results.webviewVersion = message.result.webviewVersion;
      results.binarySupported = message.result.binarySupported;
      port.postMessage(
        JSON.stringify({
          id: 2,
          port: "echo",
          op: "ping",
          params: { text: "smoke-echo" },
        }),
      );
      return;
    }
    if (message.id === 2) {
      if (message.ok) {
        results.echo = message.result.text;
        document.title = "DONE:" + message.result.text;
        setStatus("DONE");
      } else {
        results.error = message.code;
        document.title = "ERROR:" + message.code;
        setStatus("ERROR");
      }
    }
  };

  port.postMessage(
    JSON.stringify({
      id: 1,
      port: "bridge",
      op: "hello",
      params: {
        protocol: 1,
        clientVersion: "smoke",
        binarySupported: false,
        maxFrameBytes: 65536,
      },
    }),
  );
})();
