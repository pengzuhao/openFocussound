ANDROID_HOME ?= $(HOME)/Library/Android/sdk
export ANDROID_HOME
export ANDROID_SDK_ROOT := $(ANDROID_HOME)

GRADLEW := ./gradlew

.PHONY: help test build check clean

help:
	@echo "FocusSound Android Build Targets:"
	@echo "  make test   - Run :core-dsp JVM unit tests and :app debug unit tests"
	@echo "  make build  - Assemble debug APK (app/build/outputs/apk/debug/app-debug.apk)"
	@echo "  make check  - Run all unit tests and assemble debug APK"
	@echo "  make clean  - Clean all Gradle build outputs"

test:
	$(GRADLEW) :core-dsp:test :app:testDebugUnitTest

build:
	$(GRADLEW) :app:assembleDebug

check: test build

clean:
	$(GRADLEW) clean
