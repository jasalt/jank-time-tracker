#!/usr/bin/env bb
(ns launchers-test
  (:require [babashka.fs :as fs]
            [babashka.process :as p]
            [clojure.test :refer [deftest is run-tests]]))

(load-file "tools/jktt/env.clj")

(deftest compiler-flags
  (is (= ["-I" "/test dir" "-D" "QT_CORE" "-L" "/libs" "-lQt6Core"]
         (jktt.env/flags "-I/test\\ dir -DQT_CORE -pthread -L/libs -lQt6Core\n")))
  (is (= {:cmd ["/custom jank" "-O2" "-lQt" "-lcurl" "-I" "src" "compile" "jktt.qt"]
          :extra-env {"JANK_EXTRA_FLAGS" " -foo"}}
         (jktt.env/command {:executable "/custom jank" :qt ["-lQt"] :curl ["-lcurl"]
                            :env {"JANK_EXTRA_FLAGS" " -foo"}}
                           ["-O2" "-I" "src" "compile" "jktt.qt"])))
  (is (thrown-with-msg? Exception #"Cannot find" (jktt.env/executable "/missing/jank" false))))

(let [{:keys [fail error]} (run-tests 'launchers-test)]
  (System/exit (if (zero? (+ fail error)) 0 1)))
