#!/usr/bin/env bash
# The engine takes the shared crate, excluding modules owned by the desktop host.
ENGINE_DESKTOP_PATH=src/desktop

engine_source_listing() { # repository tree paths...
    local repository=$1 tree=$2
    shift 2
    # ls-tree does not accept an exclusion pathspec. A path with special
    # characters may be quoted after the tab that separates it from its object.
    git -C "$repository" ls-tree -r "$tree" -- "$@" |
        awk -F '\t' -v desktop="$ENGINE_DESKTOP_PATH" '{
            path = $2
            sub(/^"/, "", path)
            if (path != desktop && index(path, desktop "/") != 1) print
        }'
}
