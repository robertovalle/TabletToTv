(ns tablet-to-tv.core
  (:require [clojure.string :as str]
            [tablet-to-tv.google-cast :as google]))

(defonce state (atom {:loaded? false :device nil :cast-busy? false :url nil}))

(defn el [id] (.getElementById js/document id))
(defn prop [obj k] (when obj (aget obj k)))
(defn method? [obj k] (fn? (prop obj k)))
(defn set-text! [id text] (set! (.-textContent (el id)) text))
(defn status! [text error?]
  (set-text! "status" text)
  (.toggle (.-classList (el "status")) "error" (boolean error?)))

(defn http-url [value]
  (try
    (let [u (js/URL. (str/trim value))]
      (when (and (#{"http:" "https:"} (.-protocol u))
                 (not (seq (.-username u)))
                 (not (seq (.-password u))))
        u))
    (catch :default _ nil)))

(defn video [] (el "video"))
(defn remote [] (prop (video) "remote"))
(defn airplay? [] (method? (video) "webkitShowPlaybackTargetPicker"))
(defn remote-playback? [] (method? (remote) "prompt"))

(defn casting-capability []
  (cond (airplay?) :airplay
        (remote-playback?) :remote
        :else :mirror))

(defn render-capability! []
  (let [mode (casting-capability)
        btn (el "cast")]
    (set-text! "capability" (case mode :airplay "AirPlay available" :remote "Remote playback API" "No native picker"))
    (set! (.-disabled btn) (or (not (:loaded? @state)) (= mode :mirror)))
    (set! (.-textContent btn) (case mode :airplay "Choose TV with AirPlay" :remote "Choose casting device" "Native casting unavailable"))))

(defn finite-number? [x] (js/Number.isFinite x))
(defn clamp [n low high] (max low (min high n)))
(defn time-label [seconds]
  (let [n (if (finite-number? seconds) (max 0 (js/Math.floor seconds)) 0)
        h (quot n 3600) m (mod (quot n 60) 60) s (mod n 60)
        two (fn [x] (if (< x 10) (str "0" x) (str x)))]
    (if (pos? h) (str h ":" (two m) ":" (two s)) (str m ":" (two s)))))

(defn media-type [url selected]
  (if (= selected "auto")
    (let [path (str/lower-case (.-pathname (js/URL. url)))]
      (cond (str/ends-with? path ".m3u8") "application/x-mpegURL"
            (str/ends-with? path ".mpd") "application/dash+xml"
            (str/ends-with? path ".webm") "video/webm"
            :else "video/mp4"))
    selected))

(defn render-google! [& _]
  (let [phase (google/phase)
        state-key (google/cast-state)
        connected? (google/connected?)
        p (google/player)
        playing? (true? (prop p "isMediaLoaded"))
        paused? (true? (prop p "isPaused"))
        duration (prop p "duration")
        current (prop p "currentTime")
        seek? (and connected? playing? (true? (prop p "canSeek")) (finite-number? duration) (pos? duration))
        volume? (and connected? (true? (prop p "canControlVolume")))
        btn (el "google-cast")]
    (set-text! "google-status"
      (case phase
        :ready (case state-key
                 "CONNECTED" "Chromecast connected. Use the controls below or send another video."
                 "CONNECTING" "Connecting to Chromecast…"
                 "NOT_CONNECTED" "A Google Cast device is available."
                 "NO_DEVICES_AVAILABLE" "No Google Cast device detected yet. Check Wi-Fi and TV power."
                 "Google Cast is ready. Select a device to connect.")
        :insecure "Google Cast requires HTTPS (or localhost for development). You can still cast a Chrome tab manually."
        :unsupported "Google Cast Web Sender is not supported on iPad/iPhone. Use AirPlay or a compatible native app."
        :unavailable "Google Cast unavailable in this browser. Try Chrome, or use native casting / mirroring."
        "Checking Google Cast support…"))
    (set! (.-disabled btn) (or (not (google/ready?)) (not (:loaded? @state)) (:cast-busy? @state)))
    (set-text! "google-cast" (cond (:cast-busy? @state) "Connecting / loading…" connected? "Send video to Chromecast" :else "Chromecast"))
    (set! (.-hidden (el "remote-panel")) (not connected?))
    (set-text! "remote-state" (if-not playing? "Connected" (case (prop p "playerState") "PLAYING" "Playing" "PAUSED" "Paused" "BUFFERING" "Buffering" "IDLE" "Idle" "Connected")))
    (when-not (:seeking? @state)
      (set! (.-max (el "remote-seek")) (str (if seek? duration 100)))
      (set! (.-value (el "remote-seek")) (str (if seek? (clamp (if (finite-number? current) current 0) 0 duration) 0)))
      (set-text! "remote-time" (str (time-label current) " / " (if (finite-number? duration) (time-label duration) "Live"))))
    (doseq [id ["remote-seek" "remote-back" "remote-forward"]]
      (set! (.-disabled (el id)) (not seek?)))
    (set! (.-disabled (el "remote-play")) (not (and connected? playing? (or paused? (true? (prop p "canPause"))))))
    (set-text! "remote-play" (if (and playing? (not paused?)) "Pause" "Play"))
    (when-not (:adjusting-volume? @state)
      (when (finite-number? (prop p "volumeLevel"))
        (set! (.-value (el "remote-volume")) (str (* 100 (prop p "volumeLevel"))))))
    (set! (.-disabled (el "remote-volume")) (not volume?))
    (set! (.-disabled (el "remote-mute")) (not volume?))
    (set-text! "remote-mute" (if (true? (prop p "isMuted")) "Unmute" "Mute"))))

(defn finish-cast! [message error?]
  (swap! state assoc :cast-busy? false)
  (render-google!)
  (status! message error?))

(defn cast-to-google! []
  (when (and (google/ready?) (:loaded? @state) (not (:cast-busy? @state)))
    (swap! state assoc :cast-busy? true)
    (render-google!)
    (let [url (:url @state)
          mime (media-type url (.-value (el "media-type")))
          local-time (let [t (.-currentTime (video))] (if (finite-number? t) (max 0 t) 0))
          fail! (fn [_] (finish-cast! "Chromecast could not connect or play this video. Check Wi-Fi, format, and whether the receiver can access the direct URL." true))
          load! (fn []
                  (try
                    (-> (google/load-media! url mime local-time)
                        (.then (fn [_] (.pause (video)) (finish-cast! "Video sent to Chromecast. Control it here or use your TV remote if supported." false)))
                        (.catch fail!))
                    (catch :default e (fail! e))))]
      (try
        (if (google/connected?)
          (load!)
          (-> (google/request-session!) (.then (fn [_] (load!))) (.catch fail!)))
        (catch :default e (fail! e))))))

(defn remote-seek! [seconds]
  (let [limit (prop (google/player) "duration")]
    (when (and (finite-number? seconds) (finite-number? limit) (pos? limit))
      (google/seek! (clamp seconds 0 limit)))))

(defn remote-skip! [offset]
  (remote-seek! (+ (or (prop (google/player) "currentTime") 0) offset)))

(defn catch-promise! [result handler]
  (when (method? result "catch")
    (.call (prop result "catch") result handler)))

(defn connected-status! []
  (cond
    (true? (prop (video) "webkitCurrentPlaybackTargetIsWireless"))
    (status! "AirPlay is connected. Use the tablet or supported TV controls." false)
    (= "connected" (prop (remote) "state"))
    (status! "Remote playback connected. TV remote support depends on the receiver." false)
    (= "connecting" (prop (remote) "state"))
    (status! "Connecting to your TV…" false)
    :else nil))

(defn load-video! [event]
  (.preventDefault event)
  (if-let [u (http-url (.-value (el "media-url")))]
    (if (and (= "https:" (.-protocol js/location)) (= "http:" (.-protocol u)))
      (status! "Use an HTTPS video URL. This secure page may block insecure video." true)
      (do
        (swap! state assoc :loaded? true :url (.-href u))
        (set! (.-src (video)) (.-href u))
        (.load (video))
        (render-capability!)
        (render-google!)
        (status! (if (= :mirror (casting-capability))
                   "Video loaded. Choose Chromecast if available, or start playback and mirror the screen."
                   "Video loaded. Start playback or choose a TV.") false)))
    (status! "Enter a complete HTTP or HTTPS video URL." true)))

(defn choose-tv! []
  (when (:loaded? @state)
    (try
      (case (casting-capability)
        :airplay (do
                   ;; Native Safari device picker. Must run synchronously in a click handler.
                   (.call (prop (video) "webkitShowPlaybackTargetPicker") (video))
                   (status! "Select your TV in the AirPlay picker. If none appears, use screen mirroring." false))
        :remote (do
                  (status! "Choose an available casting device in your browser." false)
                  (catch-promise! (.call (prop (remote) "prompt") (remote))
                                  (fn [_] (status! "No device connected. Check Wi-Fi or use screen mirroring." false))))
        (status! "This browser cannot open a casting picker. Use system screen mirroring." false))
      (catch :default _
        (status! "The casting picker is unavailable. Use system screen mirroring instead." true)))))

(def steps
  {:ipad ["On a compatible TV, enable Apple AirPlay if necessary."
          "Open your video in Safari and start playback. If its player offers AirPlay, select that icon for video-only playback."
          "Otherwise swipe down from the top-right corner of your iPad to open Control Center."
          "Tap Screen Mirroring, select the TV and enter its on-screen code if requested."]
   :android ["On Roku, enable Settings → System → Screen mirroring (if available)."
             "Open your video in your tablet browser and start playback."
             "Open the tablet's Quick Settings. Look for Cast, Screen cast or Wireless display; the wording depends on your software version."
             "Select the TV if it appears and accept the connection on the TV. Some Android devices only support Google Cast, not Roku's Miracast-style mirroring."]
   :desktop ["For Chromecast or Google TV, open the video website in Google Chrome and start playback."
             "Open Chrome's menu → Cast, save and share → Cast. Select your Chromecast or Cast-enabled TV to share the browser tab."
             "On a Mac, Safari can also show AirPlay in compatible video players. For full-screen mirroring, use macOS Control Center → Screen Mirroring."
             "On compatible Windows devices and Roku TVs, use Win + K to connect to a wireless display."]})

(defn set-device! [device]
  (swap! state assoc :device device)
  (doseq [[id value] [["ipad" :ipad] ["android" :android] ["desktop" :desktop]]]
    (.setAttribute (el id) "aria-pressed" (str (= device value))))
  (let [container (el "steps")
        ol (.createElement js/document "ol")]
    (set! (.-textContent container) "")
    (doseq [step (get steps device)]
      (let [li (.createElement js/document "li")]
        (set! (.-textContent li) step)
        (.appendChild ol li)))
    (.appendChild container ol)))

(defn probable-device []
  (let [ua (str/lower-case (.-userAgent js/navigator))
        platform (prop js/navigator "platform")
        touch (or (prop js/navigator "maxTouchPoints") 0)]
    (cond (or (str/includes? ua "ipad") (str/includes? ua "iphone")
              (and (= platform "MacIntel") (> touch 1))) :ipad
          (str/includes? ua "android") :android
          :else :desktop)))

(defn open-site! [event]
  (.preventDefault event)
  ;; Open the site normally. Never inspect cross-origin player internals or intercept streams.
  (when-let [u (http-url (.-value (el "site-url")))]
    (.open js/window (.-href u) "_blank" "noopener,noreferrer")))

(defn attach-listeners! []
  (.addEventListener (el "media-form") "submit" load-video!)
  (.addEventListener (el "site-form") "submit" open-site!)
  (.addEventListener (el "cast") "click" choose-tv!)
  (.addEventListener (el "google-cast") "click" cast-to-google!)
  (.addEventListener (el "remote-play") "click" google/play-pause!)
  (.addEventListener (el "remote-back") "click" #(remote-skip! -10))
  (.addEventListener (el "remote-forward") "click" #(remote-skip! 10))
  (.addEventListener (el "remote-disconnect") "click" google/disconnect!)
  (.addEventListener (el "remote-mute") "click" google/mute!)
  (.addEventListener (el "remote-seek") "input"
    #(do (swap! state assoc :seeking? true)
         (set-text! "remote-time" (str (time-label (js/parseFloat (.-value (el "remote-seek")))) " / " (time-label (prop (google/player) "duration"))))))
  (.addEventListener (el "remote-seek") "change"
    #(do (swap! state assoc :seeking? false) (remote-seek! (js/parseFloat (.-value (el "remote-seek"))))))
  (.addEventListener (el "remote-seek") "blur" #(swap! state assoc :seeking? false))
  (.addEventListener (el "remote-volume") "input" #(swap! state assoc :adjusting-volume? true))
  (.addEventListener (el "remote-volume") "change"
    #(do (swap! state assoc :adjusting-volume? false) (google/volume! (/ (js/parseFloat (.-value (el "remote-volume"))) 100))))
  (.addEventListener (el "remote-volume") "blur" #(swap! state assoc :adjusting-volume? false))
  (.addEventListener (el "ipad") "click" #(set-device! :ipad))
  (.addEventListener (el "android") "click" #(set-device! :android))
  (.addEventListener (el "desktop") "click" #(set-device! :desktop))
  (.addEventListener (video) "loadedmetadata"
    #(when-not (or (:cast-busy? @state) (google/connected?))
       (status! "Video ready. Choose a TV or start playback." false)))
  (.addEventListener (video) "error"
    #(when-not (or (:cast-busy? @state) (google/connected?))
       (status! "Local playback could not load this video. Chromecast may support a different format; use an authorized, directly accessible media URL." true)))
  (.addEventListener (video) "webkitcurrentplaybacktargetiswirelesschanged"
    #(if (true? (prop (video) "webkitCurrentPlaybackTargetIsWireless"))
       (connected-status!)
       (status! "AirPlay is disconnected." false)))
  (when (remote)
    (doseq [event ["connect" "connecting"]]
      (.addEventListener (remote) event connected-status!))
    (.addEventListener (remote) "disconnect"
      #(status! "Remote playback disconnected." false))))

(defn register-worker! []
  (when (and (prop js/navigator "serviceWorker") (prop js/window "isSecureContext"))
    (let [worker (prop js/navigator "serviceWorker")]
      (catch-promise! (.register worker "./sw.js") (fn [_] nil)))))

(defn init! []
  (set-device! (probable-device))
  (render-capability!)
  (attach-listeners!)
  (google/init! (not= :ipad (probable-device)) render-google!)
  (register-worker!))

(init!)
