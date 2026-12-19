(ns jktt.build
  "Build and JIT entry points, run from the checkout root."
  (:require [babashka.fs :as fs]
            [babashka.process :as p]
            [clojure.string :as str]
            [jktt.env :as env]))

(def targets
  {:cli       {:main "jktt.cli" :output "jktt"}
   :qt        {:main "jktt.qt" :output "jktt-qt" :qt true}
   :smoke     {:main "jktt.qt-smoke-test" :output "jktt-qt-smoke" :qt true :test true}
   :kimai-gui {:main "jktt.qt-kimai-test" :output "jktt-qt-kimai" :qt true :test true}
   :gui-dev   {:main "jktt.gui-dev" :qt true :test true}
   :smoke-dev {:main "jktt.smoke-dev" :qt true :test true}})

(defn arguments [{:keys [main output qt test]} qt-src opt args]
  (let [paths (concat (when qt [qt-src]) ["src"] (when test ["test"]))]
    (concat (when output [(str "-O" opt)])
            ["-I" "src"] (when qt ["-I" qt-src])
            ["--module-path" (str/join ":" paths)]
            (if output
              ["compile" main "--name" output]
              (concat ["run-main" main] (when (seq args) (cons "--" args)))))))

(defn prepare-qt! [qt-src]
  (when-not (fs/regular-file? (fs/path qt-src "cljn_qt/core.jank"))
    (throw (ex-info (str "Cannot find cljn-qt sources at " qt-src ". Set CLJN_QT to its checkout.") {})))
  ;; Jank doesn't include native headers in its cache key.
  (let [cache "target/_cache"]
    (when (fs/directory? cache)
      (let [stamp (fs/last-modified-time cache)
            headers (mapcat #(fs/glob % "**.hpp") ["src" qt-src])]
        (when (some #(pos? (compare (fs/last-modified-time %) stamp)) headers)
          (fs/delete-tree cache))))))

(defn check-display! []
  (let [platform (or (not-empty (System/getenv "QT_QPA_PLATFORM")) "auto")
        macos? (str/starts-with? (System/getProperty "os.name") "Mac")]
    (when (and (not macos?)
               (or (= platform "auto") (str/starts-with? platform "wayland"))
               (not-any? #(seq (System/getenv %)) ["WAYLAND_DISPLAY" "WAYLAND_SOCKET" "DISPLAY"]))
      (throw (ex-info "No display. Run bb gui-dev in a graphical session (use waypipe ssh for Lima)." {})))))

(defn build! [target & args]
  (let [{:keys [qt output] :as spec} (or (targets target) (throw (ex-info (str "Unknown target: " target) {})))
        qt-src (str (fs/path (or (not-empty (System/getenv "CLJN_QT")) "../cljn-qt") "src"))
        opt (or (not-empty (System/getenv "OPT")) "2")]
    (when (= :gui-dev target) (check-display!))
    (when qt (prepare-qt! qt-src))
    (let [opts (env/command (env/environment qt) (arguments spec qt-src opt args))]
      (cond
        output (do (p/shell opts) (println "built" (str "target/" output)))
        (= :smoke-dev target) (do (fs/create-dirs "target/screenshots")
                                  (p/exec (assoc-in opts [:extra-env "QT_QPA_PLATFORM"] "offscreen")))
        :else (p/exec opts)))))
