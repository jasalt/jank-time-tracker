#!/usr/bin/env bb
(ns kimai-test
  (:require [babashka.fs :as fs]
            [babashka.process :as p]
            [clojure.string :as str]
            [clojure.test :refer [deftest is run-tests]]))

(load-file "scripts/kimai.clj")

(def token "test/with.$1&secret")

(def archive "test-results/2026-12-01T18-50-42Z/")

(deftest replay-cli
  (let [out (str (fs/create-temp-dir))
        transcript (-> (slurp (str archive "cli-transcript.txt"))
                       (str/replace "GTT_API_KEY=invalid-token jktt status" "jktt discover --api-key invalid-token")
                       (str/replace "GTT_SERVER_URL=http://127.0.0.1:9 jktt status"
                                    "jktt discover --server-url http://127.0.0.1:9 --api-key unused"))
        responses (atom (re-seq #"(?ms)^\$ (.*?)\n(.*?)\n\[exit (\d+)\]" transcript))
        home (atom nil)]
    (try
      (with-redefs [p/sh (fn [{:keys [cmd env]}]
                           (let [[_ expected text exit] (first @responses)
                                 prefix (some #(when-let [v (get env %)] (str % "=" v " "))
                                              ["GTT_API_KEY" "GTT_SERVER_URL"])]
                             (reset! home (env "HOME"))
                             (is (= @home (env "XDG_CONFIG_HOME")))
                             (is (= (str/replace expected "http://127.0.0.1:8001"
                                                 (or (System/getenv "KIMAI_URL") "http://127.0.0.1:8001"))
                                    (kimai/redact token (str prefix "jktt " (str/join " " (rest cmd))))))
                             (swap! responses next)
                             {:exit (parse-long exit) :out text}))]
        (kimai/launch! :cli [out] token))
      (is (empty? @responses))
      (is (not (fs/exists? @home)))
      (is (= (slurp (str archive "cli-results.txt")) (slurp (str out "/cli-results.txt"))))
      (is (not (str/includes? (slurp (str out "/cli-transcript.txt")) token)))
      (finally (fs/delete-tree out)))))

(deftest gui-launcher
  (let [out (str (fs/create-temp-dir)) builds (atom [])]
    (try
      (with-redefs [jktt.build/build! (fn [target] (swap! builds conj target))
                    p/sh (fn [{:keys [cmd env]}]
                           (is (nil? (env "GTT_API_KEY")))
                           (case (second cmd)
                             "configure" {:exit 0 :out "configured"}
                             "status" {:exit 0 :out "{\"running\":null}"}
                             (do (is (= out (second cmd)))
                                 (is (seq (env "QT_QPA_PLATFORM")))
                                 {:exit 0 :out (str token "\n0 failure(s), 35 passed\n")})))]
        (kimai/launch! :gui [out] token))
      (is (= [:cli :kimai-gui] @builds))
      (is (= "<redacted>\n0 failure(s), 35 passed\n" (slurp (str out "/gui-results.txt"))))
      (finally (fs/delete-tree out)))))

(deftest fail-closed
  (is (= "API key/token: <redacted>" (kimai/redact token "API key/token: *****cret")))
  (let [out (str (fs/create-temp-dir))]
    (try
      (with-redefs [jktt.build/build! (constantly nil)
                    p/sh (fn [{:keys [cmd]}]
                           (case (second cmd)
                             "configure" {:exit 0 :out "configured"}
                             "status" {:exit 0 :out "{\"running\":{\"id\":\"1\"}}"}))]
        (is (thrown-with-msg? Exception #"running timer" (kimai/launch! :gui [out] token))))
      (finally (fs/delete-tree out)))))

(let [{:keys [fail error]} (run-tests 'kimai-test)]
  (System/exit (if (zero? (+ fail error)) 0 1)))
