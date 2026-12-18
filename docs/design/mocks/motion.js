(function () {
  var params = new URLSearchParams(window.location.search);
  if (!params.has("motion")) return;

  var body = document.body;
  body.classList.add("motion");

  window.__replayMotion = function () {
    body.classList.remove("motion");
    void body.offsetWidth;
    body.classList.add("motion");
    body.classList.remove("motion-paused");
    document.querySelectorAll(".hud.is-muted").forEach(function (hud) {
      hud.classList.remove("is-muted");
      var live = hud.querySelector(".hud-live");
      if (live) live.innerHTML = "<i></i>LISTENING";
    });
  };

  window.__setMotionPaused = function (paused) {
    body.classList.toggle("motion-paused", !!paused);
    return body.classList.contains("motion-paused");
  };

  window.__isMotionPaused = function () {
    return body.classList.contains("motion-paused");
  };

  // Interactive Mic control: toggles LISTENING <-> MUTED so the motion demo feels alive.
  document.querySelectorAll(".mic-btn").forEach(function (btn) {
    btn.addEventListener("click", function () {
      var hud = btn.closest(".hud");
      if (!hud) return;
      var muted = hud.classList.toggle("is-muted");
      var live = hud.querySelector(".hud-live");
      if (live) live.innerHTML = "<i></i>" + (muted ? "MUTED" : "LISTENING");
      btn.setAttribute("aria-label", muted ? "Unmute microphone" : "Mute microphone");
    });
  });
})();
