set -e
cd /home/bill/Documents/workspace/agent-wt/omp-hd236-open
./gradlew --no-daemon --console=plain :app:testDebugUnitTest --tests "com.billmongan.herdrdroid.SettingsSummary236Test" 2>&1 | tail -25
