{ pkgs, inputs, lib, ... }:
let
  qt = pkgs.qt6;
  pluginPrefix = qt.qtbase.qtPluginPrefix;
in
{
  packages = [
    inputs.jank.packages.${pkgs.stdenv.system}.default
    qt.qtbase
    qt.qtwayland
    pkgs.curl
    pkgs.pkg-config
    pkgs.python3
    pkgs.jq
  ];

  env = {
    # Tells build.sh / run-tests that jank can load these libraries as is.
    JKTT_NIX_ENV = "1";
    QT_PLUGIN_PATH = "${qt.qtbase}/${pluginPrefix}:${qt.qtwayland}/${pluginPrefix}";
    FONTCONFIG_FILE = pkgs.makeFontsConf { fontDirectories = [ pkgs.dejavu_fonts ]; };
  };

  scripts.gui-dev.exec = ''
    cd "$DEVENV_ROOT" && exec ./build.sh gui-dev
  '';
}
