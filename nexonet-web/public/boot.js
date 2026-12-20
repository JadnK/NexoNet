// If a script or stylesheet of the panel fails to load (an old page after an update, a half finished restart),
// load the page once more from the server instead of leaving it black. Never loops: one try per minute.
(function () {
  var KEY = "nexonet-reload";
  function retry() {
    try {
      var last = Number(sessionStorage.getItem(KEY) || 0);
      if (Date.now() - last < 60000) return;
      sessionStorage.setItem(KEY, String(Date.now()));
    } catch (e) {
      return;
    }
    location.reload();
  }
  window.addEventListener(
    "error",
    function (event) {
      var el = event.target;
      if (el && (el.tagName === "SCRIPT" || (el.tagName === "LINK" && el.rel === "stylesheet"))) retry();
    },
    true,
  );
  // lazily loaded parts of the panel
  window.addEventListener("vite:preloadError", function (event) {
    event.preventDefault();
    retry();
  });
})();
