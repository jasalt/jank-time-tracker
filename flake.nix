{
  description = "Jank Time Tracker (jktt) development shell";

  # Same nixpkgs revision as ../clojurenative/flake.lock (llm-macos-fixes):
  # Qt, libcurl and jank then share one C library, so jank's JIT can load them
  # (see tools/jktt/env.clj for the non-Nix workaround this replaces).
  inputs = {
    nixpkgs.url = "github:NixOS/nixpkgs/1e69be93f90631933f1b6cb823bc985c152d2575";

    jank.url = "git+file:../clojurenative?ref=llm-macos-fixes&submodules=1";
  };

  outputs = { self, nixpkgs, jank }:
    let
      systems = [ "x86_64-linux" "aarch64-linux" "aarch64-darwin" "x86_64-darwin" ];
      forAllSystems = f: nixpkgs.lib.genAttrs systems (system: f system);
      pkgsFor = system: import nixpkgs { inherit system; };
    in
    {
      devShells = forAllSystems (system:
        let
          pkgs = pkgsFor system;
          isLinux = pkgs.stdenv.hostPlatform.isLinux;
          qt = pkgs.qt6;
          jankPkg = jank.packages.${system}.default;
          qtLibdir = "${qt.qtbase}/lib";
          pluginPath = pkgs.lib.concatStringsSep ":"
            (map (p: "${p}/${p.qtPluginPrefix}")
              ([ qt.qtbase ] ++ pkgs.lib.optionals isLinux [ qt.qtwayland ]));
          # Qt on macOS recurses into its own include_next shims when the bare
          # include dir is on -I. Expose each module's Headers under its
          # canonical <QtCore/...> name instead; jank reads the -I from
          # JANK_EXTRA_FLAGS, which its JIT honors for every namespace.
          qtCompat = pkgs.runCommand "jktt-qt-compat" { }
            (pkgs.lib.concatMapStringsSep "\n"
              (m: "mkdir -p $out/include && ln -sfn ${qtLibdir}/${m}.framework/Headers $out/include/${m}")
              [ "QtCore" "QtGui" "QtWidgets" ]);
        in
        {
          default = pkgs.mkShell {
            packages = [
              jankPkg
              qt.qtbase
              pkgs.pkg-config
              pkgs.curl
              pkgs.babashka
            ] ++ pkgs.lib.optionals isLinux [
              # setsid (util-linux) detaches the warm smoke worker from the
              # terminal; macOS has no setsid and runs it attached.
              qt.qtwayland
              pkgs.util-linux
            ];

            shellHook = ''
              export JANK=${jankPkg}/bin/jank
              # Tells tools/jktt/env.clj that jank can load these libraries as is.
              export JKTT_NIX_ENV=1
              export QT_PLUGIN_PATH=${pluginPath}
            '' + pkgs.lib.optionalString isLinux ''
              export FONTCONFIG_FILE=${pkgs.makeFontsConf { fontDirectories = [ pkgs.dejavu_fonts ]; }}
            '' + pkgs.lib.optionalString (!isLinux) ''
              export JANK_EXTRA_FLAGS="-I${qtCompat}/include -F${qtLibdir}"
            '' + ''

              # Local settings and secrets (see .env), sourced at shell entry so
              # they stay out of the Nix store.
              if [ -f "$PWD/.env" ]; then set -a; source "$PWD/.env"; set +a; fi
            '';
          };
        });
    };
}
