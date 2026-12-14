#!/bin/sh
set -eu

source_dir=$(dirname "$0")
cc -std=c11 -O2 -Wall -Wextra -Werror $(pkg-config --cflags vips) \
    "$source_dir/manga-vips-split.c" -o "$1" $(pkg-config --libs vips)
