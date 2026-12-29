.PHONY: lint test android-test check build

lint:
	./gradlew --no-daemon lintDebug

test:
	./gradlew --no-daemon testDebugUnitTest

android-test:
	./gradlew --no-daemon connectedDebugAndroidTest

check:
	./gradlew --no-daemon testDebugUnitTest lintDebug

build:
	./gradlew --no-daemon assembleDebug
