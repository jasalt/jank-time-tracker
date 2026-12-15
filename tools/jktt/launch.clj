(ns jktt.launch
  "Cold test launchers. The shell entry points set the checkout root."
  (:require [babashka.fs :as fs]
            [babashka.process :as p]
            [clojure.java.io :as io]
            [org.httpkit.server :as http]))

(load-file "tools/jktt/env.clj")

(load-file "test/echo_server.bb")

(defn run-checked! [opts summary]
  ;; Jank may print a setup exception but exit zero. Require a positive summary
  ;; as well as a successful exit, streaming output without a temporary log.
  (let [proc (p/process (assoc opts :err :out :shutdown p/destroy-tree))
        passed? (with-open [r (io/reader (:out proc))]
                  (reduce (fn [passed line]
                            (println line)
                            (or passed (re-matches summary line)))
                          false (line-seq r)))
        exit (:exit @proc)]
    (cond (not (zero? exit)) exit
          passed? 0
          :else (do (binding [*out* *err*] (println "Missing successful test summary.")) 1))))

(defn units! [selected]
  (let [args (into ["-I" "src" "--module-path" "src:test" "run-main" "jktt.test-runner" "--"] selected)
        opts (jktt.env/command (jktt.env/environment false) args)
        server (echo-server/start!)]
    (try
      (run-checked! (assoc-in opts [:extra-env "JKTT_TEST_SERVER"] (str "http://127.0.0.1:" (http/server-port server)))
                    #"tests: [1-9]\d* assertions: [1-9]\d* passed / 0 failed")
      (finally (http/server-stop! server)))))

(defn smoke! []
  (p/shell "./build.sh smoke")
  (fs/create-dirs "target/screenshots")
  (run-checked! {:cmd ["target/jktt-qt-smoke"]
                 :extra-env {"QT_QPA_PLATFORM" (or (not-empty (System/getenv "QT_QPA_PLATFORM")) "offscreen")}}
                #"assertions: [1-9]\d* passed / 0 failed"))

(defn main [[suite & args]]
  (case suite
    "smoke" (smoke!)
    "unit" (if (= "--warm" (first args))
             (if (next args)
               (do (binding [*out* *err*] (println "Usage: ./run-tests --warm (all unit namespaces only)")) 2)
               (p/exec "./run-smoke-dev" "unit"))
             (units! args))))

(when (= *file* (System/getProperty "babashka.file"))
  (System/exit (main *command-line-args*)))
