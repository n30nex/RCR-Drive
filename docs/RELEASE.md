# RCR Drive releases

## Verify a download

Download `RCR-Drive-1.0.0.apk` and `SHA256SUMS` together from the [official release](https://github.com/n30nex/RCR-Drive/releases/tag/v1.0.0). Check the checksum before installing. GitHub's provenance attestation and Android's app signature are independent checks.

```sh
sha256sum -c SHA256SUMS
gh attestation verify RCR-Drive-1.0.0.apk --repo n30nex/RCR-Drive --signer-workflow n30nex/RCR-Drive/.github/workflows/android-release.yml --source-ref refs/heads/main
apksigner verify --verbose --print-certs RCR-Drive-1.0.0.apk
```

On Windows, use `Get-FileHash -Algorithm SHA256 .\RCR-Drive-1.0.0.apk` for the first step. The APK must have one signer with this public certificate SHA-256:

```text
cb2b26379e501ac7fcb4a82e14d8540c28dfdb5e005fd3073979b466c79e2a10
```

The Android application ID is `org.canadaverse.rcr.drive` (version code 4). This deliberately does not replace the earlier preview signed with a development certificate. You can keep both installed. Future production updates need the same certificate and a higher version code.

## Maintainer process

1. Run the tests in [DEVELOPMENT.md](DEVELOPMENT.md), review the asset list and use a pull request. Update version code, version name, workflow metadata and download links together. No snapshots from private drives.
2. Dispatch **Android release** on the exact reviewed `main` commit with blank inputs. Verify the run's event, repository, SHA and result. Download that run's `unsigned-<commit>` artifact and check `SOURCE` and `SHA256SUMS`. Do not sign an APK from a PR or a local rebuild.
3. On the trusted signing machine, use the Android SDK's `apksigner` with the private release identity, `--alignment-preserved true`, v2 and v3 enabled, v1 and v4 disabled. Preserve the unsigned input. Verify the signer and alignment. Do not put passwords in commands or upload the keystore, credentials or key material.
4. Run `python tools/apk_signature.py extract unsigned.apk signed.apk` to obtain the public APK signature block. This rejects any change to app bytes. Dispatch the same workflow on the **unchanged commit** with `build_run` (step 2), `public_block` and `signed_sha256` (lowercase). Only material already public in a signed APK goes to GitHub.
5. Actions retrieves that exact run's unsigned artifact, attaches the public block, verifies the signed hash, Android signer, schemes, package, SDK, version and alignment, and attests the result. Download `production-<commit>`, verify all three checks above and compare the signed bytes against the offline copy. Install and test that verified artifact.
6. Create the matching release tag only on the verified commit. Publish the exact final Actions APK, `SHA256SUMS` and `BUILD.txt`. Re-download from the release and repeat verification. If a release must be withdrawn, stop distribution and publish a corrected higher version; do not quietly replace release bytes or switch certificates.
