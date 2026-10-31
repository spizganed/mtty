#!/bin/sh
# Stand-in for bubblewrap under proot: skip the sandbox options, apply --setenv, run the command.
while [ $# -gt 0 ]; do
  case "$1" in
    --setenv) export "$2=$3"; shift 3 ;;
    --ro-bind|--ro-bind-try|--bind|--bind-try|--symlink) shift 3 ;;
    --chdir|--dev|--tmpfs|--seccomp|--proc|--dir) shift 2 ;;
    --clearenv|--unshare-all|--die-with-parent|--unshare-net|--new-session) shift ;;
    --*) shift ;;
    *) exec "$@" ;;
  esac
done
