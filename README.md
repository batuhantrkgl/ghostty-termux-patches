# ghostty-termux-patches

Local modifications and untracked files from `~/projects/ghostty-termux` (based on `termux/termux-app` commit in `BASE_COMMIT.txt`), plus `build_libghostty_vt.sh` from `~/projects/ghostty-vt-android`.

## Restore
```sh
git clone https://github.com/termux/termux-app.git ghostty-termux
cd ghostty-termux
git checkout "$(cat ../ghostty-termux-patches/BASE_COMMIT.txt)"
git apply ../ghostty-termux-patches/ghostty-termux.patch
cp -a ../ghostty-termux-patches/untracked/. .
```
