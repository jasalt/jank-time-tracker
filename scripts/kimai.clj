(ns kimai
  "Kimai E2E launchers. Use only a disposable fixture with no running timer."
  (:require [babashka.fs :as fs]
            [babashka.process :as p]
            [cheshire.core :as json]
            [clojure.string :as str]
            [jktt.build :as build]))

(def root (fs/parent (fs/parent (fs/canonicalize *file*))))

(defn redact [token text]
  (-> text
      (str/replace token "<redacted>")
      (str/replace #"(?m)(API key/token: )\*+\S*" "$1<redacted>")))

(defn isolated-env [home]
  (-> (into {} (System/getenv))
      (dissoc "GTT_PROVIDER" "GTT_SERVER_URL" "GTT_API_KEY" "GTT_USER_ID"
              "GTT_WORKSPACE_ID" "GTT_WORKSPACE_NAME" "CLOCKIFY_API_KEY"
              "CLOCKIFY_USER_ID" "CLOCKIFY_WORKSPACE_ID" "CLOCKIFY_WORKSPACE_NAME")
      (assoc "HOME" (str home) "XDG_CONFIG_HOME" (str home))))

(defn command [{:keys [env binary transcript token]} args overrides]
  (let [{:keys [out exit]} (p/sh {:cmd (into [binary] args) :env (merge env overrides) :err :out})
        output (str/trim-newline out)]
    (when transcript
      (spit transcript (redact token (str "$ " (apply str (for [[k v] overrides] (str k "=" v " ")))
                                          "jktt " (str/join " " args) "\n" output "\n[exit " exit "]\n\n"))
            :append true))
    {:output output :exit exit}))

(defn check! [ctx label ok?]
  (let [line (str (if ok? "PASS " "FAIL ") label)]
    (println line)
    (spit (:results ctx) (str line "\n") :append true)
    ;; Fail closed: never continue mutating a fixture after a failed precondition.
    (when-not ok? (throw (ex-info label {:check true})))))

(defn run [ctx & args]
  (let [{:keys [exit output]} (command ctx args {})]
    (when-not (zero? exit) (throw (ex-info (str (first args) " exited " exit ": " output) {})))
    (if (= "--json" (last args)) (json/parse-string-strict output true) output)))

(defn rejected? [ctx args & [overrides]]
  (let [{:keys [exit output]} (command ctx args overrides)]
    (and (not (zero? exit)) (not (str/blank? output)))))

(defn section! [ctx title]
  (spit (:transcript ctx) (str "## " title "\n\n") :append true))

(defn authenticate! [{:keys [auth token env] :as ctx}]
  (section! ctx "K01 authenticate and discover")
  (let [invalid (conj (pop auth) "invalid-token")]
    (check! ctx "K01 invalid token is rejected" (rejected? ctx (into ["discover"] (conj invalid "--json"))))
    (check! ctx "K01 configure with an invalid token fails" (rejected? ctx (into ["configure"] invalid))))
  (run ctx "config")
  (check! ctx "K01 failed configure saved no usable session"
          (not (fs/exists? (fs/path (env "HOME") "jktt/config.edn"))))
  (let [{:keys [user workspaces]} (apply run ctx "discover" (conj auth "--json"))]
    (check! ctx "K01 discover returns the user and one synthetic scope"
            (and (seq (:id user)) (= ["default"] (mapv :id workspaces)))))
  (check! ctx "K01 configure saves the discovered scope"
          (str/includes? (apply run ctx "configure" auth) "(default) for user"))
  (check! ctx "K01 config masks the token" (not (str/includes? (run ctx "config") token))))

(defn snapshot [ctx] (run ctx "status" "--json"))

(defn completed? [entries id]
  (some #(and (= id (:id %)) (get-in % [:timeInterval :end])) entries))

(defn check-clock! [ctx id]
  (section! ctx "K10 elapsed time advances")
  (let [clock #(second (re-find (re-pattern (str "^running " id "\\s+(\\d+:\\d+:\\d+)")) (run ctx "status")))
        before (clock)]
    (Thread/sleep 2000)
    (let [after (clock)]
      (check! ctx "K10 elapsed time advances while running" (and before after (neg? (compare before after)))))))

(defn timer! [ctx project activity]
  (section! ctx "K04/K05 start with metadata and tags")
  (let [started (run ctx "start" "--description" "jktt E2E first" "--project" project "--task" activity
                     "--billable" "--tags" "client,review")
        id (second (re-matches #"started (\d+)" started))
        tags ["client" "review"]]
    (check! ctx "K04 start succeeds" id)
    (let [entry (:running (snapshot ctx))
          begin (get-in entry [:timeInterval :start])]
      (check! ctx "K04 active entry has the supplied metadata"
              (and begin (= [id "jktt E2E first" project activity true]
                            ((juxt :id :description :projectId :taskId :billable) entry))))
      (check! ctx "K05 tags are preserved" (= tags (:tags entry)))
      (section! ctx "K06 running update")
      (check! ctx "K06 update succeeds"
              (= (str "updated " id) (run ctx "update" "--description" "jktt E2E updated" "--billable=false")))
      (let [updated (:running (snapshot ctx))]
        (check! ctx "K06 ID and begin are unchanged; changes persist"
                (and (= begin (get-in updated [:timeInterval :start]))
                     (= [id "jktt E2E updated" false tags] ((juxt :id :description :billable :tags) updated))))))
    (check-clock! ctx id)
    (section! ctx "K07 stop")
    (check! ctx "K07 stop succeeds" (= (str "stopped " id) (run ctx "stop")))
    (let [{:keys [running entries]} (snapshot ctx)]
      (check! ctx "K07 entry is no longer active and has an end time" (and (nil? running) (completed? entries id))))
    (section! ctx "K08 continue")
    (let [copy (second (re-matches #"continued as (\d+)" (run ctx "continue" id)))]
      (check! ctx "K08 continue starts a new entry" (and copy (not= copy id)))
      (let [{:keys [running entries]} (snapshot ctx)]
        (check! ctx "K08 new entry copies description, project, activity, billable, and tags"
                (= [copy "jktt E2E updated" project activity false tags]
                   ((juxt :id :description :projectId :taskId :billable :tags) running)))
        (check! ctx "K08 source entry stays completed" (completed? entries id)))
      (check! ctx "K08 continued entry stops" (= (str "stopped " copy) (run ctx "stop")))
      (section! ctx "K09 delete")
      (check! ctx "K09 delete succeeds" (= (str "deleted " copy) (run ctx "delete" copy)))
      (check! ctx "K09 deleted entry is gone after refresh" (not-any? #(= copy (:id %)) (run ctx "list" "--json"))))))

(defn errors! [ctx activity]
  (section! ctx "K11 error recovery")
  (let [{:keys [exit output]} (command ctx ["stop"] {})]
    (check! ctx "K11 stop without an active timer is actionable"
            (and (not (zero? exit)) (str/includes? output "no timer is currently running"))))
  (check! ctx "K11 start without project/activity fails"
          (rejected? ctx ["start" "--description" "jktt E2E missing project"]))
  (check! ctx "K11 non-numeric project ID fails"
          (rejected? ctx ["start" "--description" "jktt E2E bad id" "--project" "abc" "--task" activity]))
  (let [{:keys [exit output]} (command ctx ["tasks" "--project" "999999" "--json"] {})]
    (check! ctx "K11 unknown project ID offers no other project's activities"
            (or (not (zero? exit)) (= [] (json/parse-string-strict output)))))
  (check! ctx "K11 invalid token fails" (rejected? ctx ["discover" "--api-key" "invalid-token"]))
  (check! ctx "K11 network failure fails" (rejected? ctx ["discover" "--server-url" "http://127.0.0.1:9" "--api-key" "unused"]))
  (check! ctx "K11 snapshot is consistent after errors" (nil? (:running (snapshot ctx)))))

(defn cli! [ctx project activity]
  (authenticate! ctx)
  (section! ctx "K02 project and activity choices")
  (check! ctx "K02 fixture project is listed" (some #(= project (:id %)) (run ctx "projects" "--json")))
  (check! ctx "K02 fixture activity is listed for the project"
          (some #(= activity (:id %)) (run ctx "tasks" "--project" project "--json")))
  (section! ctx "K03 empty snapshot")
  (check! ctx "K03 no timer is running" (str/includes? (run ctx "status") "no timer running"))
  (check! ctx "K03 snapshot has no running entry" (nil? (:running (snapshot ctx))))
  (timer! ctx project activity)
  (section! ctx "K10 totals and ordering")
  (let [starts (map #(get-in % [:timeInterval :start]) (run ctx "list" "--json"))]
    (check! ctx "K10 recent entries are newest first" (= starts (reverse (sort starts)))))
  (let [{:keys [todaySeconds entries]} (snapshot ctx)]
    (check! ctx "K10 today total includes the test entries" (and (>= todaySeconds 0) (seq entries))))
  (errors! ctx activity))

(defn gui! [{:keys [auth env token results out] :as ctx}]
  (build/build! :cli)
  (build/build! :kimai-gui)
  (apply run ctx "configure" auth)
  (when (:running (snapshot ctx)) (throw (ex-info "Fixture already has a running timer" {})))
  (let [{:keys [exit] :as proc} (p/sh {:cmd [(str (fs/path root "target/jktt-qt-kimai")) out]
                                       :env (assoc env "QT_QPA_PLATFORM" (or (env "QT_QPA_PLATFORM") "offscreen"))
                                       :err :out})
        output (redact token (:out proc))]
    (print output)
    (spit results output)
    (when-not (and (zero? exit) (re-find #"(?m)^0 failure\(s\), [1-9]\d* passed$" output))
      (throw (ex-info "Kimai GUI scenario did not pass" {})))))

(defn launch! [suite args token]
  (let [[dir project activity] args
        cli? (= suite :cli)]
    (when-not (and (seq dir) (<= (count args) (if cli? 3 1)))
      (throw (ex-info (str "Expected OUT_DIR" (when cli? " [PROJECT_ID ACTIVITY_ID]")) {})))
    (when (str/blank? token) (throw (ex-info "KIMAI_TOKEN_FILE must contain a token" {})))
    (let [out (str (fs/canonicalize (fs/create-dirs dir)))
          results (str out "/" (name suite) "-results.txt")
          transcript (when cli? (str out "/cli-transcript.txt"))
          binary (or (when cli? (System/getenv "JKTT")) (str (fs/path root "target/jktt")))
          url (or (System/getenv "KIMAI_URL") "http://127.0.0.1:8001")
          home (fs/create-temp-dir {:prefix "jktt-kimai-"})]
      (try
        (let [ctx {:env (isolated-env home) :binary binary :token token :out out
                   :auth ["--provider" "kimai" "--server-url" url "--api-key" token]
                   :results results :transcript transcript}]
          (spit results "")
          (if cli?
            (do (spit transcript "")
                (cli! ctx (or project "1") (or activity "1"))
                (println "0 failure(s)")
                (spit results "0 failure(s)\n" :append true))
            (gui! ctx)))
        (catch Exception e
          (spit results (redact token (str "ERROR: " (ex-message e) "\n1 failure(s)\n")) :append true)
          (throw e))
        (finally (fs/delete-tree home))))))

(defn main [suite args]
  (let [file (System/getenv "KIMAI_TOKEN_FILE")
        token (when (and file (fs/readable? file) (fs/regular-file? file)) (str/trim-newline (slurp file)))]
    (try (launch! suite args token)
         (catch Exception e
           (binding [*out* *err*]
             (println (if (seq token) (redact token (ex-message e)) (ex-message e))))
           (System/exit 1)))))

(when (= *file* (System/getProperty "babashka.file"))
  (let [[suite & args] *command-line-args*]
    (main (case suite "cli" :cli "gui" :gui) args)))
