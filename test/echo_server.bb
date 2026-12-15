#!/usr/bin/env bb
(ns echo-server
  "Local HTTP fixture for the curl transport tests."
  (:require [cheshire.core :as json]
            [clojure.string :as str]
            [org.httpkit.server :as http]))

(defn handler [{:keys [request-method uri query-string headers body] :as request}]
  (let [method (str/upper-case (name request-method))
        [_ route n] (re-matches #"/(status|empty|big|stream)/(\d+)" uri)
        size (some-> n parse-long)]
    (case route
      "status" {:status size :body method}
      "empty" {:status size}
      ("big" "stream")
      (if (and size (<= size 8388609))
        (let [data (byte-array size (byte 120))]
          (if (= route "big")
            {:body data}
            (http/as-channel request {:on-open (fn [ch]
                                                 (http/send! ch {:body data} false)
                                                 (http/close ch))})))
        {:status 400})
      {:headers {"Content-Type" "application/json"}
       :body (json/generate-string {:method method :headers headers
                                    :path (str uri (when query-string (str "?" query-string)))
                                    :body (when body (not-empty (slurp body :encoding "UTF-8")))})})))

(defn start! []
  (http/run-server handler {:ip "127.0.0.1" :port 0 :legacy-return-value? false}))

(when (= *file* (System/getProperty "babashka.file"))
  (println (http/server-port (start!)))
  (flush)
  @(promise))
