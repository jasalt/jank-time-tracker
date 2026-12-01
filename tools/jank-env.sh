# Sourced by run-tests and build.sh. Sets JANK, JANK_EXTRA_FLAGS and the
# `curl_flags` and `qt_flags` arrays (jank wants "-I", "dir" as separate words).
#
# In `devenv shell` (JKTT_NIX_ENV=1, see devenv.nix) jank, Qt and libcurl come
# from one nixpkgs, share a glibc, and everything works as is: the flags come
# from pkg-config.
#
# Otherwise, with a Nix-built jank and the system's libraries (the legacy
# setup): a Nix-built jank runs on Nix glibc, older than the one the system
# libraries need, and jank loads every module into its JIT (also when
# compiling), which must dlopen them. So the compiler runs from a copy patched
# to use the system loader, with /usr/lib64 first in its RUNPATH; it sits next
# to a `lib` link so it still finds its resources. Binaries link with the system
# loader and skip the link-time glibc version check. JANK_EXTRA_FLAGS needs its
# leading space: the Nix wrapper joins it to its own flags with ':' while jank
# splits on spaces.
#
# target/sysinc holds only the system headers we need: putting /usr/include on
# the path would shadow the Nix glibc headers jank compiles with.

# "-I/path -DNAME -lfoo" from pkg-config as separate words, one per line.
pkg_flags() {
  local f
  for f in $(pkg-config --cflags --libs "$@"); do
    case $f in
      -I*|-D*|-L*) printf '%s\n%s\n' "${f:0:2}" "${f:2}" ;;
      -l*) printf '%s\n' "$f" ;;
    esac
  done
}

if [[ -n ${JKTT_NIX_ENV:-} ]]; then
  JANK=${JANK:-jank}
  command -v "$JANK" >/dev/null || { echo "jank is not on PATH in this devenv shell." >&2; exit 1; }
  mapfile -t curl_flags < <(pkg_flags libcurl)
  mapfile -t qt_flags < <(pkg_flags Qt6Widgets)
  return 0 2>/dev/null || exit 0
fi

# A fresh shell may no longer be in the Nix environment used for the last
# build. The cached lib link identifies that exact installation; use its
# original wrapper so the normal Nix setup (including linker flags) runs.
if [[ -z ${JANK:-} ]] && ! command -v jank >/dev/null && [[ -x target/jank-sys/lib/../bin/jank ]]; then
  JANK=$PWD/target/jank-sys/lib/../bin/jank
fi
JANK=${JANK:-jank}
if ! jank_cmd=$(command -v "$JANK") || [[ ! -x $jank_cmd ]]; then
  printf 'Cannot find jank executable (%s). Run inside `devenv shell`, activate your jank environment or set JANK=/path/to/jank.\n' "$JANK" >&2
  exit 1
fi
jank_real=$(readlink -f "$jank_cmd")
if [[ $jank_real == /nix/store/* ]]; then
  nix_bin=$(dirname "$jank_real")
  sys=$PWD/target/jank-sys
  if [[ ! -x $sys/bin/.jank-wrapped || $sys/bin/.jank-wrapped -ot $nix_bin/.jank-wrapped ]]; then
    mkdir -p "$sys/bin"
    install -m 755 "$nix_bin/.jank-wrapped" "$sys/bin/.jank-wrapped"
    rpath=$(patchelf --print-rpath "$sys/bin/.jank-wrapped")
    patchelf --set-interpreter /lib64/ld-linux-x86-64.so.2 \
             --set-rpath "/usr/lib64:$rpath" "$sys/bin/.jank-wrapped"
    ln -sfn "$(dirname "$nix_bin")/lib" "$sys/lib"
    { sed '$d' "$nix_bin/jank"
      echo "exec \"$sys/bin/.jank-wrapped\" \"\$@\""; } > "$sys/bin/jank"
    chmod +x "$sys/bin/jank"
  fi
  JANK=$sys/bin/jank
  export JANK_EXTRA_FLAGS=" -Wl,--allow-shlib-undefined -Wl,--dynamic-linker=/lib64/ld-linux-x86-64.so.2${JANK_EXTRA_FLAGS:+ $JANK_EXTRA_FLAGS}"
fi

mkdir -p target/sysinc
ln -sfn /usr/include/curl target/sysinc/curl
curl_flags=(-I target/sysinc -L /usr/lib64 -lcurl)
mapfile -t qt_flags < <(pkg_flags Qt6Widgets)
