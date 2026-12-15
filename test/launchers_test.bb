#!/usr/bin/env bb
(ns launchers-test
  (:require [clojure.test :refer [deftest is run-tests]]
            [jktt.build :as build]
            [jktt.launch]))

(deftest compiler-flags
  (is (= ["-I" "/test dir" "-D" "QT_CORE" "-L" "/libs" "-lQt6Core"]
         (jktt.env/flags "-I/test\\ dir -DQT_CORE -pthread -L/libs -lQt6Core\n")))
  (is (= {:cmd ["/custom jank" "-O2" "-lQt" "-lcurl" "-I" "src" "compile" "jktt.qt"]
          :extra-env {"JANK_EXTRA_FLAGS" " -foo"}}
         (jktt.env/command {:executable "/custom jank" :qt ["-lQt"] :curl ["-lcurl"]
                            :env {"JANK_EXTRA_FLAGS" " -foo"}}
                           ["-O2" "-I" "src" "compile" "jktt.qt"])))
  (is (thrown-with-msg? Exception #"Cannot find" (jktt.env/executable "/missing/jank" false))))

(deftest target-arguments
  (let [args #(build/arguments (build/targets %1) "qt src" "0" %2)]
    (is (= ["-O0" "-I" "src" "--module-path" "src" "compile" "jktt.cli" "--name" "jktt"]
           (args :cli nil)))
    (is (= ["-O0" "-I" "src" "-I" "qt src" "--module-path" "qt src:src:test"
            "compile" "jktt.qt-kimai-test" "--name" "jktt-qt-kimai"] (args :kimai-gui nil)))
    (is (= ["-I" "src" "-I" "qt src" "--module-path" "qt src:src:test"
            "run-main" "jktt.smoke-dev" "--" "unit"] (args :smoke-dev ["unit"])))
    (is (= ["run-main" "jktt.gui-dev"] (take-last 2 (args :gui-dev nil))))))

(deftest process-result
  (let [run (fn [script]
              (binding [*out* (java.io.StringWriter.) *err* (java.io.StringWriter.)]
                (jktt.launch/run-checked! {:cmd ["sh" "-c" script]} #"assertions: [1-9]\d* passed / 0 failed")))]
    (is (zero? (run "echo 'assertions: 1 passed / 0 failed'")))
    (is (= 7 (run "echo 'assertions: 1 passed / 0 failed'; exit 7")))
    (is (= 1 (run "echo 'setup failed' >&2")))
    (is (= 1 (run "echo 'assertions: 0 passed / 0 failed'")))))

(deftest unit-server-lifetime
  (let [url (atom nil)]
    (with-redefs [jktt.env/environment (fn [qt?] (is (false? qt?)) {:executable "jank" :env {"EXTRA" "kept"}})
                  jktt.launch/run-checked! (fn [{:keys [cmd extra-env]} _]
                                             (is (= ["--" "jktt.http-test"] (take-last 2 cmd)))
                                             (is (= "kept" (extra-env "EXTRA")))
                                             (reset! url (str (extra-env "JKTT_TEST_SERVER") "/status/200"))
                                             (is (= "GET" (slurp @url)))
                                             (throw (ex-info "launch failed" {})))]
      (is (thrown-with-msg? Exception #"launch failed" (jktt.launch/units! ["jktt.http-test"]))))
    (is (thrown? java.io.IOException (slurp @url)))))

(let [{:keys [fail error]} (run-tests 'launchers-test)]
  (System/exit (if (zero? (+ fail error)) 0 1)))
