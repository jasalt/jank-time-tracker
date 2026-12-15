#!/usr/bin/env bb
(ns smoke-dev-test
  "Exercise the real supervisor against an isolated, cheap stand-in for Jank."
  (:require [babashka.fs :as fs]
            [babashka.process :as p]
            [babashka.http-client :as client]
            [org.httpkit.server :as http]
            [clojure.string :as str]
            [clojure.test :refer [deftest is run-tests use-fixtures]]))

(load-file "test/echo_server.bb")

(def worker "#!/bin/sh
case $JKTT_TEST_SERVER in http://127.0.0.1:*) ;; *) exit 1;; esac
cmd=$1
while true; do
  echo \"worker $$ command $cmd\"
  if test -f hang; then exec sleep 30; fi
  case $cmd in unit*|all*)
    if test -f fail-unit; then echo 'tests: 1 assertions: 1 passed / 1 failed'; else echo 'tests: 1 assertions: 1 passed / 0 failed'; fi;;
  esac
  case $cmd in run*|all*)
    if test -f fail; then echo 'assertions: 1 passed / 1 failed'; else echo 'assertions: 1 passed / 0 failed'; fi;;
  esac
  echo 'Enter: repeat | v: reload view | t: reload tests | q: quit'
  read -r cmd || exit 0
done
")

(def ^:dynamic *root* nil)

(defn path [name] (str (fs/path *root* name)))

(defn call [& [action expected]]
  (let [proc (p/process {:cmd (cond-> ["bb" (path "run-smoke-dev.clj")] action (conj action))
                         :out :string :err :out :extra-env {"CLJN_QT" (path "qt")}})
        {:keys [exit out]} (deref (future @proc) 10000 nil)]
    (when-not exit (p/destroy-tree proc))
    (is (= (or expected 0) exit) out)
    (str/trim (or out ""))))

(deftest response-framing
  ;; Both oversized requests must exercise distinct curl limit checks.
  (let [server (echo-server/start!)
        url (str "http://127.0.0.1:" (http/server-port server))]
    (try
      (let [fetch #(client/get (str url "/" % "/128") {:as :bytes})
            big (fetch "big") stream (fetch "stream")]
        (is (= "128" (get-in big [:headers "content-length"])))
        (is (nil? (get-in stream [:headers "content-length"])))
        (is (= "chunked" (get-in stream [:headers "transfer-encoding"])))
        (is (= 128 (count (:body big)) (count (:body stream)))))
      (finally (http/server-stop! server)))))

(deftest reuse-and-invalidation
  (is (= "stopped" (call "status")))
  (let [cold (call)]
    (is (str/includes? cold "cold start"))
    (is (str/includes? (call) "warm"))
    (spit (path "src/jktt/qt.jank") "new view")
    (spit (path "test/jktt/gui_checks.jank") "new checks")
    (is (str/includes? (call) (str (first (str/split-lines cold)) " jktt.qt jktt.gui-checks jktt.qt-smoke-test"))))
  (spit (path "src/header.hpp") "")
  (is (str/includes? (call) "cold start"))
  (is (str/includes? (call "restart") "cold start"))
  (call "stop")
  (is (= "stopped" (call "status"))))

(defn pid [output] (second (re-find #"worker (\d+)" output)))

(deftest concurrent-startup
  (let [runs (mapv deref (mapv #(future (call %)) ["unit" "run" "all"]))]
    (is (= 1 (count (filter #(str/includes? % "cold start") runs))))
    (is (apply = (map pid runs)))))

(deftest timeout-and-idle-cleanup
  (let [id (pid (call))]
    (spit (path "hang") "")
    (is (str/includes? (call "unit" 1) "timed out"))
    (is (not (fs/exists? (str "/proc/" id))))
    (fs/delete (path "hang")))
  (let [id (pid (call))]
    (Thread/sleep 2500)
    (is (= "stopped" (call "status")))
    (is (not (fs/exists? (str "/proc/" id))))))

(deftest failures-and-recovery
  (let [id (pid (call))]
    (is (some? id))
    (when id (p/shell "kill" "-KILL" id)))
  (is (str/includes? (call) "cold start"))
  (doseq [failure ["fail-unit" "fail"]]
    (spit (path failure) "")
    (is (str/includes? (call "all" 1) "1 failed"))
    (fs/delete (path failure))
    (is (str/includes? (call "all") "cold start"))))

(deftest shared-suites-and-reload-order
  (let [src (path "src/jktt/domain.jank") test (path "test/jktt/domain_test.jank")]
    (spit src "(defn example [] 1)")
    (spit test "(deftest example (is true))")
    (let [unit (call "unit") id (pid unit)]
      (is (str/includes? unit "cold start"))
      (is (not (str/includes? unit "\nassertions:")))
      (is (= id (pid (call))))
      (spit src "(defn example [] 2)")
      (spit test "(deftest example (is (= 2 (example))))")
      (is (str/includes? (call "all") (str "worker " id " command all jktt.domain jktt.domain-test")))
      (spit test "(deftest renamed (is true))")
      (is (str/includes? (call "unit") "cold start")))))

(defn -main []
  (let [{:keys [fail error]} (run-tests 'smoke-dev-test)]
    (System/exit (if (zero? (+ fail error)) 0 1))))

(defn isolated [test]
  (binding [*root* (fs/create-temp-dir {:prefix "smoke-dev-"})]
    (try
      (doseq [dir ["src/jktt" "test/jktt" "test" "tools/jktt" "qt/src"]] (fs/create-dirs (path dir)))
      (doseq [file ["src/jktt/qt.jank" "test/jktt/gui_checks.jank" "tools/jktt/env.clj" "tools/jktt/build.clj" "tools/jktt/launch.clj" "devenv.nix"]]
        (spit (path file) ""))
      (fs/copy "test/echo_server.bb" (path "test/echo_server.bb"))
      (spit (path "run-smoke-dev.clj") (-> (slurp "run-smoke-dev.clj")
                                          (str/replace "(* 15 60 1000)" "2000")
                                          (str/replace "run-ms 300000" "run-ms 500")))
      (spit (path "bb.edn") (pr-str '{:paths ["tools"] :tasks {build:smoke-dev (babashka.process/exec "./worker" (first *command-line-args*))}}))
      (spit (path "worker") worker)
      (doseq [file ["worker" "run-smoke-dev.clj"]] (fs/set-posix-file-permissions (path file) "rwx------"))
      (try (test) (finally (call "stop")))
      (finally (fs/delete-tree *root*)))))

(use-fixtures :each isolated)

(-main)
