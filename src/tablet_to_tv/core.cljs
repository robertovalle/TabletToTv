(ns tablet-to-tv.core
  (:require [clojure.string :as str]))

(defonce state (atom {:loaded? false :device nil}))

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
    (set-text! "capability" (case mode :airplay "AirPlay available" :remote "Remote playback API" "Mirroring only"))
    (set! (.-disabled btn) (or (not (:loaded? @state)) (= mode :mirror)))
    (set! (.-textContent btn) (case mode :airplay "Choose TV with AirPlay" :remote "Choose casting device" "Use system screen mirroring"))))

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
        (swap! state assoc :loaded? true)
        (set! (.-src (video)) (.-href u))
        (.load (video))
        (render-capability!)
        (status! (if (= :mirror (casting-capability))
                   "Video loaded. Start playback, then use system screen mirroring."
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
             "Select the TV if it appears and accept the connection on the TV. Some Android devices only support Google Cast, not Roku's Miracast-style mirroring."]})

(defn set-device! [device]
  (swap! state assoc :device device)
  (doseq [[id value] [["ipad" :ipad] ["android" :android]]]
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
    (if (or (str/includes? ua "ipad") (str/includes? ua "iphone")
            (and (= platform "MacIntel") (> touch 1)))
      :ipad
      :android)))

(defn open-site! [event]
  (.preventDefault event)
  ;; Open the site normally. Never inspect cross-origin player internals or intercept streams.
  (when-let [u (http-url (.-value (el "site-url")))]
    (.open js/window (.-href u) "_blank" "noopener,noreferrer")))

(defn attach-listeners! []
  (.addEventListener (el "media-form") "submit" load-video!)
  (.addEventListener (el "site-form") "submit" open-site!)
  (.addEventListener (el "cast") "click" choose-tv!)
  (.addEventListener (el "ipad") "click" #(set-device! :ipad))
  (.addEventListener (el "android") "click" #(set-device! :android))
  (.addEventListener (video) "loadedmetadata"
    #(if (= :mirror (casting-capability))
       (status! "Video ready. Start playback and use screen mirroring." false)
       (status! "Video ready. Choose your TV or start playback." false)))
  (.addEventListener (video) "error"
    #(status! "This video could not load. The link or format may be unsupported, or it may require a particular website/player." true))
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
  (register-worker!))

(init!)
