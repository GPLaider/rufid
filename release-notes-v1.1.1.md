# Rufid 1.1.1

If Rufid stopped with `MASS_STORAGE_RESET` before it could read your USB drive, this update may help. Rufid now checks whether the drive is ready and reads its capacity. If both checks succeed, it skips the initial USB reset.

**Updating Rufid does not require reformatting the drive.** Writing an image still erases the data on the selected drive. Back up important files first.

## What changed

- The new connection sequence applies to standard USB mass storage connections using Bulk-Only Transport (alternate setting 0, LUN 0). Experimental high-throughput modes keep their previous startup sequence.
- Each failed readiness transfer triggers a single recovery attempt. If recovery fails, Rufid stops. It never automatically retries a write whose outcome is unknown.
- The build now checks that the bundled third-party notices match the source.

## Verification

Tests cover USB command order, recovery failures and cleanup with a simulated Android USB connection. We have not verified this release on physical USB drives, PC firmware or Secure Boot systems.

The source archive is `Rufid-v1.1.1-source.tar.gz`. The APK and source archive each include a separate `.sha256` file.
