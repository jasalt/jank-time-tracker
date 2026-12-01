# Sourced by run-tests and build.sh. Sets JANK and JANK_EXTRA_FLAGS, and
# prepares target/sysinc, for building against the system's libcurl and Qt.
#
# A Nix-built jank runs on Nix glibc, older than the one the system libraries
# need, and jank loads every module into its JIT (also when compiling), which
# must dlopen them. So the compiler runs from a copy patched to use the system
# loader, with /usr/lib64 first in its RUNPATH; it sits next to a `lib` link so
# it still finds its resources. Binaries link with the system loader and skip
# the link-time glibc version check. JANK_EXTRA_FLAGS needs its leading space:
# the Nix wrapper joins it to its own flags with ':' while jank splits on spaces.
#
# target/sysinc holds only the system headers we need: putting /usr/include on
# the path would shadow the Nix glibc headers jank compiles with.

# A fresh shell may no longer be in the Nix environment used for the last
# build. The cached lib link identifies that exact installation; use its
# original wrapper so the normal Nix setup (including linker flags) runs.
if [[ -z ${JANK:-} ]] && ! command -v jank >/dev/null && [[ -x target/jank-sys/lib/../bin/jank ]]; then
  JANK=$PWD/target/jank-sys/lib/../bin/jank
fi
JANK=${JANK:-jank}
if ! jank_cmd=$(command -v "$JANK") || [[ ! -x $jank_cmd ]]; then
  printf 'Cannot find jank executable (%s). Activate your jank environment or set JANK=/path/to/jank.\n' "$JANK" >&2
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
