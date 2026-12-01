(ns kmet.net.test-self-contained
  "Guard: kmet.net.* may require only kmet.host.* and kmet.net.* namespaces,
   statically or through a literal `(requiring-resolve 'kmet.…)`."
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.test :refer [deftest is]]
            [babashka.fs :as fs]))

(defn- source-files [root]
  (letfn [(walk [dir]
            (mapcat (fn [f] (if (fs/directory? f) (walk f) [f]))
                    (fs/list-dir dir)))]
    (->> (walk root)
         (filter #(re-find #"\.clj[ca]?$" (str %)))
         (map str)
         sort)))

(defn- read-forms [path]
  (with-open [r (java.io.PushbackReader. (io/reader path))]
    (let [eof (Object.)]
      (binding [*read-eval* false]
        (loop [acc []]
          (let [form (read {:eof eof :auto-resolve (fn [alias] (symbol "kmet.scan" (name alias)))} r)]
            (if (identical? form eof)
              acc
              (recur (conj acc form)))))))))

(defn- ns-requires [ns-form]
  (when (and (seq? ns-form) (= 'ns (first ns-form)))
    (let [clause (some #(when (and (seq? %) (= :require (first %))) (rest %))
                       ns-form)]
      (if clause
        (letfn [(libs [form prefix]
                  (cond
                    (vector? form) (when (symbol? (first form))
                                     [(symbol (str prefix (when prefix ".") (first form)))])
                    (list? form) (mapcat #(libs % (first form)) (rest form))
                    (symbol? form) [(symbol (str prefix (when prefix ".") form))]
                    :else []))]
          (->> (mapcat #(libs % nil) clause)
               (filter #(str/starts-with? (str %) "kmet."))
               (remove #(or (str/starts-with? (str %) "kmet.host.")
                            (str/starts-with? (str %) "kmet.net.")))
               distinct
               set))
        #{}))))

(defn- upward-requires [path]
  (when-let [ns-form (first (read-forms path))]
    (ns-requires ns-form)))

(defn- quoted-symbol [form]
  (let [form (if (and (seq? form) (= 'quote (first form))) (second form) form)]
    (when (symbol? form) form)))

(defn- requiring-resolve-targets [path]
  (->> (read-forms path)
       (tree-seq coll? seq)
       (keep (fn [form]
               (when (and (seq? form) (= 'requiring-resolve (first form)))
                 (let [v (quoted-symbol (second form))]
                   (when (and v
                              (str/starts-with? (str v) "kmet.")
                              (not (str/starts-with? (str v) "kmet.host."))
                              (not (str/starts-with? (str v) "kmet.net.")))
                     v)))))
       distinct))

(deftest net-is-self-contained
  (doseq [f (source-files "src/kmet/net")
          :let [deps (upward-requires f)]]
    (is (empty? deps)
        (str f " must not require kmet.* namespaces outside kmet.net.* and"
             " kmet.host.*, found: " (vec deps)))))

(deftest net-does-not-resolve-upward-at-runtime
  (doseq [f (source-files "src/kmet/net")
          :let [targets (requiring-resolve-targets f)]]
    (is (empty? targets)
        (str f " resolves an upper-layer namespace at runtime: " (vec targets)
             " — kmet.net.* may resolve only kmet.host.* and kmet.net.*"))))
