-include .tv.env

ADB_BIN ?= adb
ADB := $(if $(ADB_SERIAL),$(ADB_BIN) -s $(ADB_SERIAL),$(ADB_BIN))
PKG := com.halo.tvhome
GUARD := $(PKG)/$(PKG).Guard
OUT ?= /tmp/tvos-screen.png

.DEFAULT_GOAL := help
.PHONY: help build connect tv-check tv-claim tv-release tv-status volume-ui-halo volume-ui-stock deploy debloat restore font wallpaper video-wallpaper apple-wallpapers fit-wallpapers add-wallpaper screenshot logs e2e clean

help:
	@echo "Halo Home (TVOS) targets:"
	@echo "  make build                 Build halo/build/HaloHome.apk"
	@echo "  make connect               Connect (if TV_IP is set) and verify ADB device"
	@echo "  make deploy                Build, install, configure permissions/Guard, and launch"
	@echo "  make debloat               Backup TV state, debloat Fire OS 7, push DNSFilter hosts"
	@echo "  make restore               Restore Fire OS 7 packages, policies, and screensaver"
	@echo "  make font                  Push UI font via ./install-font.sh"
	@echo "  make wallpaper FILE=<path> Push and set wallpaper via ./set-wallpaper.sh"
	@echo "  make video-wallpaper FILE=<path> [NAME=<name>]  Push and set video wallpaper via ./set-video-wallpaper.sh"
	@echo "  make apple-wallpapers            Install Apple animated aerials and still wallpapers via ./install-apple-wallpapers.sh"
	@echo "  make more-wallpapers             Install 10 more stills + 3 more videos per category via ./install-more-wallpapers.sh"
	@echo "  make add-wallpaper SRC=<file-or-url> [CATEGORY=nature] [NAME=...] [SET=1]  Fit any image/video (local or URL), push it + its clock depth mask"
	@echo "  make fit-wallpapers [SIZE=...] [DRY_RUN=1] [STILLS=1] [NO_DEPTH=1]  Fit TV wallpapers to the screen and (re)build clock depth masks"
	@echo "  make volume-ui-stock       Bring back Fire OS's gray volume bar (Halo's glass HUD hides itself)"
	@echo "  make volume-ui-halo        Use Halo's Liquid Glass volume HUD (deploy does this)"
	@echo "  make screenshot [OUT=...]  Capture TV screenshot to $(OUT)"
	@echo "  make logs                  Stream HaloHome and crash logs"
	@echo "  make e2e                   Run on-device Playwright regression tests (tests/e2e; claims/releases the TV itself)"
	@echo "  make clean                 Remove halo/build"
	@echo ""
	@echo "TV sharing (agents MUST use these; see AGENTS.md):"
	@echo "  make tv-status             Who holds the TV (from SageOx murmurs)"
	@echo "  make tv-claim NOTE=\"...\"   Murmur that you are using the TV"
	@echo "  make tv-release [NOTE=...] Murmur that you are done with the TV"
	@echo "  Every target that writes to the TV refuses to run while another agent holds it"
	@echo "  (and claims it for you if it is free). TV_FORCE=1 only when the user says take over."
	@echo ""
	@echo "Optional .tv.env (git-ignored): TV_IP=<ip>  ADB_SERIAL=<serial>"

build:
	./halo/build.sh

# TV claims ride on SageOx murmurs (topic "tv"), so parallel agents never drive the TV at once.
tv-check:
	@MAKE_TARGET="$(MAKECMDGOALS)" TV_NOTE="$(NOTE)" ./tv-lock.sh check

tv-claim:
	@./tv-lock.sh claim "$(NOTE)"

tv-release:
	@./tv-lock.sh release "$(NOTE)"

tv-status:
	@./tv-lock.sh status

# On-device regression tests. Depends only on `connect`: the Playwright global setup/teardown
# claims and releases the TV (tv-lock.sh), so do NOT also run tv-check here. TV_SKIP_LOCK=1 disables that.
e2e: connect
	@cd tests/e2e && (npm ci --silent 2>/dev/null || npm install --silent)
	cd tests/e2e && ADB_SERIAL="$(ADB_SERIAL)" npx playwright test

connect:
	@if [ -n "$(TV_IP)" ]; then $(ADB_BIN) connect $(TV_IP):5555; fi
	@state=$$($(ADB) get-state 2>/dev/null || true); \
	if [ "$$state" != "device" ]; then \
		echo "error: no ADB device ready (state: $${state:-none}). Connect a TV or set TV_IP in .tv.env" >&2; \
		exit 1; \
	fi
	@echo "connected: $$($(ADB) get-serialno 2>/dev/null || echo device)"

# build is phony, and build.sh clears build/ before compiling, so deploy always installs a fresh APK.
deploy: tv-check build connect
	$(ADB) install -r halo/build/HaloHome.apk
	$(ADB) shell "mkdir -p /sdcard/Android/data/$(PKG)/files/fonts"
	$(ADB) push halo/fonts/InterVariable.ttf /sdcard/Android/data/$(PKG)/files/fonts/
	$(ADB) shell dumpsys deviceidle whitelist +$(PKG)
	$(ADB) shell appops set $(PKG) AUTO_START allow >/dev/null 2>&1 || true
	$(ADB) shell appops set $(PKG) REQUEST_INSTALL_PACKAGES allow >/dev/null 2>&1 || true
	$(ADB) shell appops set $(PKG) WRITE_SETTINGS allow >/dev/null 2>&1 || true
	$(ADB) shell pm grant $(PKG) android.permission.ACCESS_FINE_LOCATION >/dev/null 2>&1 || true
	$(ADB) shell appops write-settings >/dev/null 2>&1 || true
	$(ADB) shell cmd notification allow_listener $(PKG)/$(PKG).MediaListener
	$(ADB) shell settings put system sound_effects_enabled 0
	$(ADB) shell settings put global alarm_manager_constants min_futurity=0
	$(ADB) shell settings put secure screensaver_components $(PKG)/.ArtModeDream
	$(ADB) shell settings put secure screensaver_enabled 1
	$(ADB) shell settings put global systemui_volume_controller 0
	$(ADB) shell appops set $(PKG) PROJECT_MEDIA allow
	@orig=$$($(ADB) shell settings get secure enabled_accessibility_services 2>/dev/null | tr -d '\r'); \
	[ "$$orig" = "null" ] && orig=""; \
	cur=$$(printf '%s' "$$orig" | tr ':' '\n' | { grep -vxF -e "$(GUARD)" -e "$(PKG)/.Guard" -e "tv.dumbtv.home/tv.dumbtv.home.Guard" -e "" || true; } | paste -sd: -); \
	if [ -n "$$cur" ]; then cur="$$cur:$(GUARD)"; else cur="$(GUARD)"; fi; \
	$(ADB) shell settings put secure accessibility_enabled 0; \
	$(ADB) shell settings put secure enabled_accessibility_services '""'; \
	sleep 1; \
	$(ADB) shell settings put secure enabled_accessibility_services "$$cur"; \
	$(ADB) shell settings put secure accessibility_enabled 1
	@bound=0; \
	for i in 1 2 3 4 5 6 7 8 9 10; do \
		if $(ADB) shell dumpsys accessibility 2>/dev/null | grep -q -E "Service\[label=(Halo home button|$(PKG)\.Guard),"; then \
			bound=1; break; \
		fi; \
		sleep 1; \
	done; \
	if [ "$$bound" != "1" ]; then \
		echo "error: Halo home button accessibility service did not bind" >&2; \
		exit 1; \
	fi; \
	echo "verified: Halo home button is bound"
	$(ADB) shell am start -n $(PKG)/.HomeActivity

debloat: tv-check connect
	$(if $(ADB_SERIAL),ADB_SERIAL="$(ADB_SERIAL)" )./debloat.sh

restore: tv-check connect
	$(if $(ADB_SERIAL),ADB_SERIAL="$(ADB_SERIAL)" )./restore.sh

font: tv-check connect
	$(if $(ADB_SERIAL),ANDROID_SERIAL="$(ADB_SERIAL)" )./install-font.sh

wallpaper: tv-check connect
	@test -n "$(FILE)" || { echo "usage: make wallpaper FILE=<path>" >&2; exit 1; }
	$(if $(ADB_SERIAL),ANDROID_SERIAL="$(ADB_SERIAL)" )./set-wallpaper.sh "$(FILE)"

video-wallpaper: tv-check connect
	@test -n "$(FILE)" || { echo "usage: make video-wallpaper FILE=<path> [NAME=<name>]" >&2; exit 1; }
	$(if $(ADB_SERIAL),ANDROID_SERIAL="$(ADB_SERIAL)" )./set-video-wallpaper.sh "$(FILE)" $(if $(NAME),"$(NAME)")

apple-wallpapers: tv-check connect
	$(if $(ADB_SERIAL),ADB_SERIAL="$(ADB_SERIAL)" )./install-apple-wallpapers.sh

more-wallpapers: tv-check connect
	$(if $(ADB_SERIAL),ADB_SERIAL="$(ADB_SERIAL)" )./install-more-wallpapers.sh

fit-wallpapers: tv-check connect
	$(if $(ADB_SERIAL),ADB_SERIAL="$(ADB_SERIAL)" )./fit-wallpapers.sh $(if $(SIZE),--size "$(SIZE)") $(if $(DRY_RUN),--dry-run) $(if $(STILLS),--stills) $(if $(NO_DEPTH),--no-depth)

add-wallpaper: tv-check connect
	@test -n "$(SRC)" || { echo "usage: make add-wallpaper SRC=<file-or-url> [CATEGORY=...] [NAME=...] [SET=1]" >&2; exit 1; }
	$(if $(ADB_SERIAL),ADB_SERIAL="$(ADB_SERIAL)" )./add-wallpaper.sh $(if $(CATEGORY),--category "$(CATEGORY)") $(if $(NAME),--name "$(NAME)") $(if $(SET),--set) "$(SRC)"

# Fire OS SystemUI unregisters its volume bar while this stock Android switch is 0; Halo's Guard
# then shows the Liquid Glass volume HUD instead. Settings only: nothing on /system changes.
volume-ui-halo: tv-check connect
	$(ADB) shell settings put global systemui_volume_controller 0

volume-ui-stock: tv-check connect
	$(ADB) shell settings put global systemui_volume_controller 1

screenshot: connect
	@$(ADB) exec-out screencap -p | python3 -c 'import sys; d = sys.stdin.buffer.read(); i = d.find(b"\x89PNG\r\n\x1a\n"); sys.exit("error: no PNG header in screencap output") if i < 0 else open(sys.argv[1], "wb").write(d[i:])' "$(OUT)"
	@echo "saved $(OUT)"

logs: connect
	$(ADB) logcat -s AndroidRuntime:E HaloHome:D

clean:
	rm -rf halo/build
