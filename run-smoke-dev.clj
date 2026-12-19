#!/usr/bin/env bb
(ns smoke-dev
  "One checkout-local Jank worker for unit tests and offscreen GUI scenarios."
  (:require [babashka.fs :as fs]
            [babashka.process :as p]
            [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [org.httpkit.server :as http])
  (:import [java.net StandardProtocolFamily UnixDomainSocketAddress ConnectException]
           [java.nio.channels Channels ServerSocketChannel SocketChannel]
           [java.security MessageDigest]
           [java.util.concurrent TimeUnit]))

(def root (fs/parent (fs/canonicalize *file*)))
(def state (fs/path root "target/smoke-dev"))
(def socket-path
  ;; AF_UNIX paths are limited to 104 bytes on macOS and 108 on Linux; a long
  ;; checkout path overflows that. Fall back to a short hashed name in the
  ;; system temp dir, unique per checkout.
  (let [in-state (fs/path state "runner-bb.sock")]
    (if (< (count (str in-state)) 100)
      in-state
      (fs/path (System/getProperty "java.io.tmpdir")
               (str "jktt-runner-" (format "%08x" (Math/abs (hash (str state)))) ".sock")))))
(def address (UnixDomainSocketAddress/of socket-path))
(def idle-ms (* 15 60 1000))
(def run-ms 300000)
(def prompt "Enter: repeat | v: reload view | t: reload tests | q: quit")
(def script (fs/path root "run-smoke-dev.clj"))
(def echo-file (fs/path root "test/echo_server.bb"))
(load-file (str (fs/path root "test/echo_server.bb")))
(def reload-order ["domain" "jsonx" "clockify" "kimai" "config" "log" "view_model"
                   "app" "cli" "qt" "gui_checks" "qt_smoke_test"])
(defn sha [bytes]
  (format "%064x" (java.math.BigInteger. 1 (.digest (MessageDigest/getInstance "SHA-256") bytes))))

(defn fingerprint [data] (sha (.getBytes (pr-str data) "UTF-8")))

(defn environment []
  (fingerprint [(mapv #(System/getenv %) ["JANK" "JANK_EXTRA_FLAGS" "JKTT_NIX_ENV" "CLJN_QT" "PKG_CONFIG_PATH"])
                (str (fs/which (or (System/getenv "JANK") "jank"))) (str (fs/which "bb"))
                (sha (fs/read-all-bytes script)) (sha (fs/read-all-bytes echo-file))]))

(defn inputs []
  (let [qt (fs/path (.resolve root (or (System/getenv "CLJN_QT") "../cljn-qt")) "src")
        files (concat (map #(fs/path root %) ["bb.edn" "tools/jktt/build.clj" "tools/jktt/env.clj" "tools/jktt/launch.clj" "run-smoke-dev.clj" "flake.nix"])
                      (mapcat #(filter fs/regular-file? (fs/glob % "**"))
                              [(fs/path root "src") (fs/path root "test") qt]))
        hot (atom {})
        hashes (for [file (sort files)
                     :let [path (str (fs/relativize root file))
                           [_ stem] (re-matches #"(?:src|test)/jktt/(\w+)\.jank" path)
                           data (fs/read-all-bytes file)]]
                 [path (if (or (some #{stem} reload-order)
                               (re-matches #"test/jktt/(?!qt_)\w+_test\.jank" path))
                         (do (swap! hot assoc stem (sha data))
                             ;; :reload leaves deleted vars (including deftests) behind.
                             (re-seq #"(?m)^\((?:ns|def\S*)\s+(?:\^:\S+\s+)*\S+" (String. data "UTF-8")))
                         (sha data))])]
    {:cold (fingerprint (vec hashes)) :hot @hot}))

(defn reloads [old current]
  (let [changed (set (for [[k v] current :when (not= v (get old k))] k))
        changed (cond-> changed (changed "gui_checks") (conj "qt_smoke_test"))]
    (for [k (distinct (concat reload-order (sort changed))) :when (changed k)]
      (str "jktt." (str/replace k "_" "-")))))

(defn timed [ms label f]
  (let [task (future (f))]
    (try
      (let [result (deref task ms ::timeout)]
        (when (= ::timeout result) (throw (ex-info (str label " timed out") {})))
        result)
      (finally (future-cancel task)))))

(defn- rss-kib [pid]
  ;; /proc on Linux, ps on macOS. Some sandboxes (e.g. nono) deny
  ;; process-info syscalls outright; then RSS is unreadable and reuse
  ;; falls back to aliveness only.
  (or (try
        (let [status (String. (fs/read-all-bytes (str "/proc/" pid "/status")))
              rss (second (re-find #"VmRSS:\s+(\d+)" status))]
          (when rss (parse-long rss)))
        (catch Exception _ nil))
      (try
        (-> (p/sh "ps" "-o" "rss=" "-p" (str pid)) :out str/trim parse-long)
        (catch Exception _ nil))))

(defn reusable? [worker]
  (when (and worker (p/alive? worker))
    (let [rss (rss-kib (.pid (:proc worker)))]
      (or (nil? rss) (< rss (* 4 1024 1024))))))

(defn stop! [worker]
  (when worker
    (let [proc (:proc worker)]
      (try (.close (:in worker)) (catch java.io.IOException _))
      (when-not (.waitFor proc 3 TimeUnit/SECONDS)
        (.destroyForcibly proc)
        (.waitFor proc))
      (.close (:out worker)))))

(defn scenario! [worker suite]
  (let [out (StringBuilder.)]
    (loop []
      (let [line (.readLine (:reader worker))]
        (cond
          (nil? line) [1 (str out "Worker exited before completing the scenario.\n")]
          (= line prompt)
          (let [output (str out)
                unit (re-find #"(?m)^tests: [1-9]\d* assertions: [1-9]\d* passed / 0 failed$" output)
                smoke (re-find #"(?m)^assertions: [1-9]\d* passed / 0 failed$" output)]
            [(if (case suite "unit" unit "run" smoke "all" (and unit smoke)) 0 1) output])
          :else (do (.append out line) (.append out "\n") (recur)))))))

(defn run-suite! [worker port {:keys [suite cold hot]}]
  (let [start (System/nanoTime)
        old @worker
        reuse (and (reusable? old) (= cold (:cold old)))
        libs (when reuse (reloads (:hot old) hot))
        label (cond (not reuse) "cold start" (seq libs) (str "reload " (str/join " " libs)) :else "warm")]
    (if reuse
      (let [in (:in old)]
        (.write in (.getBytes (str (str/join " " (cons suite libs)) "\n")))
        (.flush in))
      (do (stop! old)
          (let [proc (p/process {:dir (str root) :err :out :shutdown p/destroy-tree
                                 :extra-env {"JKTT_TEST_SERVER" (str "http://127.0.0.1:" port)}}
                                "bb" "build:smoke-dev" suite)]
            (reset! worker (assoc proc :reader (io/reader (:out proc)))))))
    (swap! worker assoc :hot hot :cold cold)
    (let [[code output] (timed run-ms "test worker" #(scenario! @worker suite))]
      (when (pos? code) (stop! @worker) (reset! worker nil))
      [code (str output (format "smoke-dev: %s, %.1fs\n" label (/ (- (System/nanoTime) start) 1e9)))])))

(defn receive [channel]
  (edn/read-string (.readLine (io/reader (Channels/newInputStream channel)))))

(defn send! [channel value]
  (.write (Channels/newOutputStream channel) (.getBytes (str (pr-str value) "\n") "UTF-8")))

(defn handle! [conn worker port]
  (try
    (let [request (timed 10000 "request" #(receive conn))]
      (send! conn
             (case request
               "stop" (do (stop! @worker) (reset! worker nil) [0 ""])
               "status" [0 (if (and @worker (p/alive? @worker))
                             (str "running (worker " (.pid (:proc @worker)) ")\n") "worker stopped\n")]
               (run-suite! worker port request)))
      (not= request "stop"))
    (catch Exception e
      (stop! @worker) (reset! worker nil)
      (try (send! conn [1 (str "smoke-dev: " (ex-message e) "\n")]) (catch Exception _))
      true)))

(defn serve! []
  (let [worker (atom nil)
        echo (echo-server/start!)]
    (try
      (with-open [server (ServerSocketChannel/open StandardProtocolFamily/UNIX)]
        (.bind server address)
        (loop []
          (when-let [conn (deref (future (.accept server)) idle-ms nil)]
            (when (with-open [c conn] (handle! c worker (http/server-port echo)))
              (recur)))))
      (finally (stop! @worker) (http/server-stop! echo)))))

(defn connect []
  (when (fs/exists? socket-path)
    (try (SocketChannel/open address) (catch ConnectException _ nil))))

(defn start! []
  (fs/delete-if-exists socket-path)
  ;; setsid detaches the worker from the calling terminal; macOS has no setsid,
  ;; so the worker stays in this terminal's process group.
  (let [detach (if (str/starts-with? (System/getProperty "os.name") "Mac") [] ["setsid"])
        proc (apply p/process {:dir (str root) :in (io/file "/dev/null") :out (io/file (str state "/runner.log")) :err :out}
                        (into detach ["bb" (str script) "--serve"]))]
    (loop [tries 200]
      (or (connect)
          (if (and (pos? tries) (p/alive? proc))
            (do (Thread/sleep 25) (recur (dec tries)))
            (do (p/destroy proc) (throw (ex-info "startup failed; see target/smoke-dev/runner.log" {}))))))))

(defn request! [conn request]
  (with-open [c conn]
    (send! c request)
    (or (timed 320000 "runner" #(receive c))
        (throw (ex-info "runner disconnected; see target/smoke-dev/runner.log" {})))))

(defn client! [action]
  (fs/create-dirs state {:posix-file-permissions "rwx------"})
  (with-open [file (java.io.RandomAccessFile. (str state "/lock") "rw")
              lock (.lock (.getChannel file))]
    (let [stamp (str state "/environment")
          env (environment)
          conn (connect)
          run? (not (#{"stop" "status"} action))
          cold? (or (= action "restart") (not (and (fs/exists? stamp) (= env (slurp stamp)))))
          conn (if (and conn run? cold?) (do (request! conn "stop") nil) conn)]
      (if-not run?
        (if conn (request! conn action) [0 "stopped\n"])
        (let [sources (inputs)
              conn (or conn (let [c (start!)] (spit stamp env) c))
              [code :as result] (request! conn (assoc sources :suite (if (= action "restart") "run" action)))]
          (when (and (zero? code) (not= sources (inputs)))
            (throw (ex-info "sources changed during test run; run again" {})))
          result)))))

(let [[action & extra] *command-line-args*
      action (or action "run")]
  (cond
    (= action "--serve") (serve!)
    (or extra (not (#{"unit" "run" "all" "status" "stop" "restart"} action)))
    (do (println "Usage: bb smoke:dev [run|unit|all|status|stop|restart]")
        (System/exit (if (#{"-h" "--help"} action) 0 2)))
    :else
    (try (let [[code output] (client! action)]
           (print output) (flush) (System/exit code))
         (catch Exception e
           (binding [*out* *err*] (println "smoke-dev:" (ex-message e)))
           (System/exit 1)))))
