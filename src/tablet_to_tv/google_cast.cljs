(ns tablet-to-tv.google-cast)

;; Use the official Web Sender SDK, loaded in the page on supported browsers.
;; String property names keep SDK calls independent of Closure's externs.
(defonce sdk (atom {:phase :pending :context nil :player nil :controller nil}))

(defn prop [obj k] (when obj (aget obj k)))
(defn path [& ks] (reduce prop js/window ks))
(defn call [obj name & args] (.apply (prop obj name) obj (to-array args)))
(defn construct [constructor & args] (.construct js/Reflect constructor (to-array args)))
(defn phase [] (:phase @sdk))
(defn context [] (:context @sdk))
(defn player [] (:player @sdk))
(defn controller [] (:controller @sdk))
(defn ready? [] (= :ready (phase)))
(defn session [] (when (ready?) (call (context) "getCurrentSession")))
(defn connected? [] (boolean (session)))
(defn cast-state [] (when (ready?) (call (context) "getCastState")))

(defn init! [enabled? on-change]
  (cond
    (not enabled?) (do (swap! sdk assoc :phase :unsupported) (on-change))
    (not (prop js/window "isSecureContext"))
    (do (swap! sdk assoc :phase :insecure) (on-change))
    :else
    (let [unavailable! (fn [] (swap! sdk assoc :phase :unavailable) (on-change))
          initialize! (fn [available?]
                        (if-not available?
                          (unavailable!)
                          (try
                            (let [ctx (call (path "cast" "framework" "CastContext") "getInstance")
                                  _ (call ctx "setOptions"
                                          #js {:receiverApplicationId (path "chrome" "cast" "media" "DEFAULT_MEDIA_RECEIVER_APP_ID")
                                               :autoJoinPolicy (path "chrome" "cast" "AutoJoinPolicy" "TAB_AND_ORIGIN_SCOPED")})
                                  p (construct (path "cast" "framework" "RemotePlayer"))
                                  c (construct (path "cast" "framework" "RemotePlayerController") p)]
                              (swap! sdk assoc :phase :ready :context ctx :player p :controller c)
                              (doseq [event ["CAST_STATE_CHANGED" "SESSION_STATE_CHANGED"]]
                                (call ctx "addEventListener" (path "cast" "framework" "CastContextEventType" event) on-change))
                              (call c "addEventListener" (path "cast" "framework" "RemotePlayerEventType" "ANY_CHANGE") on-change)
                              (on-change))
                            (catch :default _ (unavailable!)))))]
      (aset js/window "__onGCastApiAvailable" initialize!)
      (if (path "cast" "framework" "CastContext")
        (initialize! true)
        (let [script (.createElement js/document "script")]
          (set! (.-src script) "https://www.gstatic.com/cv/js/sender/v1/cast_sender.js?loadCastFramework=1")
          (set! (.-async script) true)
          (.addEventListener script "error" unavailable!)
          (.appendChild (.-head js/document) script))))))

(defn request-session! [] (call (context) "requestSession"))
(defn load-media! [url mime start-time]
  (let [info (construct (path "chrome" "cast" "media" "MediaInfo") url mime)
        request (construct (path "chrome" "cast" "media" "LoadRequest") info)]
    (aset request "autoplay" true)
    (aset request "currentTime" start-time)
    (call (session) "loadMedia" request)))

(defn play-pause! [] (when (connected?) (call (controller) "playOrPause")))
(defn seek! [seconds]
  (when (and (connected?) (prop (player) "canSeek"))
    (aset (player) "currentTime" seconds)
    (call (controller) "seek")))
(defn volume! [level]
  (when (and (connected?) (prop (player) "canControlVolume"))
    (aset (player) "volumeLevel" level)
    (call (controller) "setVolumeLevel")))
(defn mute! [] (when (and (connected?) (prop (player) "canControlVolume")) (call (controller) "muteOrUnmute")))
(defn disconnect! [] (when (connected?) (call (context) "endCurrentSession" true)))
