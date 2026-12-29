# Maintaining the F-Droid recipe

[Rufid is listed on F-Droid](https://f-droid.org/packages/io.github.rufid/).
The [inclusion request](https://gitlab.com/fdroid/fdroiddata/-/merge_requests/40885)
has merged. F-Droid builds, signs and publishes each update independently.

Use the [official recipe in fdroiddata](https://gitlab.com/fdroid/fdroiddata/-/blob/master/metadata/io.github.rufid.yml)
to check which builds have been accepted. The
[copy in this repository](../metadata/io.github.rufid.yml) records the last
sync. Check the package page for versions that users can install.

## Check an update

1. Look for an [existing update request](https://gitlab.com/fdroid/fdroiddata/-/merge_requests?scope=all&state=opened&search=Rufid)
   before preparing another one. Check the latest pipeline and the commit it tested.
   If a newer tag appeared during review, reproduce the update on a local
   copy of the request's source branch to preserve its pending build entries.
2. In a clean branch of `fdroiddata`, run the commands below. The recipe
   tracks `v` tags. Keep the full commit hash for each build. For example,
   `git rev-parse v1.1.1^{commit}` in Rufid returns
   `84348e9965ae09292408aa40fd72180fe0bdc633` (version code 9).
3. Compare the proposed `versionName` and `versionCode` with the tagged
   `app/build.gradle.kts`. Keep previous build entries. Check that the
   current version fields match the latest proposed build.
4. Test the proposed recipe in an isolated build environment with the SDK,
   NDK and host packages for that tag. Review any changes to payload sources,
   licenses and package dependencies. Keep Fastlane text and screenshots current.
5. After the update merges, sync the accepted file back to Rufid.

```bash
fdroid checkupdates --auto io.github.rufid
fdroid rewritemeta io.github.rufid
fdroid lint io.github.rufid
git diff -- metadata/io.github.rufid.yml
fdroid build --test --no-tarball io.github.rufid:9  # replace 9 with the proposed code
```

## Check payload changes

The [source build policy](../FDROID_SOURCE_BUILD_POLICY.md) and
[payload review notes](../FDROID.md#payloads) describe the FreeDOS, UEFI:NTFS,
wimlib, NTFS-3G and 7-Zip builds. Rufid 1.1.1 lacks the x64 NTFS boot driver.
The subsequent EfiFs integration needs a new release tag before F-Droid can
pick it up. The [FreeDOS partition fix](../PAYLOAD_SUPPLY_CHAIN.md#freedos-bios-check)
also postdates 1.1.1. Check the [UEFI results](../docs/VIRTUAL_BOOT_VALIDATION.md)
for the exact limits of the boot tests.

Use the [full build instructions](../README.md#build-from-source) to check the
current Rufid source separately from the tagged F-Droid build.
