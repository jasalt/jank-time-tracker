(ns jktt.env
  "Resolve Jank and its native dependencies from the checkout root."
  (:require [babashka.fs :as fs]
            [babashka.process :as p]
            [clojure.string :as str]))

(def ^:private macos?
  (str/starts-with? (System/getProperty "os.name") "Mac"))

(defn flags [text]
  ;; Jank expects -I, -D and -L values as separate arguments. On macOS
  ;; pkg-config also emits -F<dir> (dropped: the JIT parses neither -F nor
  ;; -iframework) and `-framework X`; map the latter to jank's --framework
  ;; plus -l<libdir>/X.framework/X so the dylib both links and loads.
  (let [tokens (mapcat (fn [[_ option value]]
                         (let [value (str/replace value "\\ " " ")]
                           (if (= option "-l") [(str option value)] [option value])))
                       (re-seq #"(?:^|\s)(-[IDLl]|--?framework)((?:\\ |\S)+)" text))
        libdir (when (and macos? (some #(str/starts-with? % "-framework") tokens))
                 (str/trim (:out (p/check (p/sh "pkg-config" "--variable=libdir" "Qt6Core")))))]
    (loop [[tok & more] tokens, out []]
      (cond
        (nil? tok) out
        (contains? #{"-framework" "--framework"} tok)
        (let [framework (first more)]
          (recur (rest more)
                 (cond-> (into out ["--framework" framework])
                   (and macos? (seq libdir))
                   (into [(str "-l" libdir "/" framework ".framework/" framework)]))))
        (str/starts-with? tok "-F") (recur more out)
        :else (recur more (conj out tok))))))

(defn- pkg-flags [lib]
  (flags (:out (p/check (p/sh "pkg-config" "--cflags" "--libs" lib)))))

(defn executable [explicit nix?]
  (let [name (or (not-empty explicit) "jank")]
    (or (fs/which name)
        ;; The lib link identifies the original Nix wrapper after leaving the shell.
        (when-not (or (seq explicit) nix?) (fs/which "target/jank-sys/lib/../bin/jank"))
        (throw (ex-info (str "Cannot find " name ". Run inside `nix develop` or set JANK=/path/to/jank.") {})))))

(defn- patch! [bin]
  ;; When Nix Jank dlopens Fedora Qt, both must use the system glibc. Patch a
  ;; private copy, retaining the Nix wrapper's exports and lib resource layout.
  (let [sys (fs/absolutize "target/jank-sys")
        source (fs/path bin ".jank-wrapped")
        dest (fs/path sys "bin/.jank-wrapped")
        wrapper (fs/path sys "bin/jank")
        lib (fs/path (fs/parent bin) "lib")]
    (fs/create-dirs (fs/parent dest))
    (with-open [file (java.io.RandomAccessFile. (str sys "/patch.lock") "rw")
                lock (.lock (.getChannel file))]
      (when-not (and (fs/executable? wrapper) (fs/executable? dest)
                     (= lib (fs/canonicalize (fs/path sys "lib")))
                     (empty? (fs/modified-since dest [source (fs/path bin "jank")])))
        (let [tmp (str dest ".tmp")
              lines (str/split-lines (slurp (str (fs/path bin "jank"))))]
          (when-not (str/starts-with? (peek lines) "exec ")
            (throw (ex-info "Unrecognized Nix Jank wrapper" {})))
          (p/shell "install" "-m" "755" (str source) tmp)
          (let [rpath (str/trim (:out (p/check (p/sh "patchelf" "--print-rpath" tmp))))]
            (p/shell "patchelf" "--set-interpreter" "/lib64/ld-linux-x86-64.so.2"
                     "--set-rpath" (str "/usr/lib64:" rpath) tmp))
          (fs/move tmp dest {:atomic-move true :replace-existing true})
          (p/shell "ln" "-sfn" (str lib) (str sys "/lib"))
          (spit (str wrapper) (str (str/join "\n" (pop lines)) "\nexec \"$(dirname \"$0\")/.jank-wrapped\" \"$@\"\n"))
          (fs/set-posix-file-permissions wrapper "rwxr-xr-x"))))
    (str wrapper)))

(defn environment [qt?]
  (let [nix? (seq (System/getenv "JKTT_NIX_ENV"))
        jank (fs/canonicalize (executable (System/getenv "JANK") nix?))
        patch? (and (not nix?) (str/starts-with? (str jank) "/nix/store/"))
        extra (System/getenv "JANK_EXTRA_FLAGS")]
    {:executable (if patch? (patch! (fs/parent jank)) (str jank))
     ;; The Nix wrapper joins these with ':' while Jank splits on spaces.
     :env (if patch?
            {"JANK_EXTRA_FLAGS" (str " -Wl,--allow-shlib-undefined -Wl,--dynamic-linker=/lib64/ld-linux-x86-64.so.2"
                                     (when (seq extra) (str " " extra)))}
            {})
     :curl (if nix?
             (pkg-flags "libcurl")
             (do ;; Do not shadow Jank's libc headers with all of /usr/include.
               (fs/create-dirs "target/sysinc")
               (p/shell "ln" "-sfn" "/usr/include/curl" "target/sysinc/curl")
               ["-I" "target/sysinc" "-L" "/usr/lib64" "-lcurl"]))
     :qt (if qt? (pkg-flags "Qt6Widgets") [])}))

(defn command [{:keys [executable qt curl env]} args]
  (let [[opts rest-args] (split-with #(str/starts-with? % "-O") args)]
    {:cmd (vec (concat [executable] opts qt curl rest-args)) :extra-env env}))
