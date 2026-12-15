#!/usr/bin/env bash
exec bb "$(dirname "$0")/kimai.clj" gui "$@"
