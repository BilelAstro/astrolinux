#!/usr/bin/env python3
"""Manual APK builder for AstroLinux (no Gradle, no dependencies):
aapt2 -> javac -> d8 -> zipalign -> apksigner.
targetSdk 28 on purpose: Android 10+ blocks execve() from app-writable
storage for targetSdk 29+, which would break the Alpine userland."""
import os, shutil, subprocess, zipfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
ANDROID = os.path.join(ROOT, "android")
BUILD = os.path.join(ANDROID, "build-manual")
OUT = os.path.join(ROOT, "..", "astrolinux-v0.4.1.apk")

def run(cmd):
    shown, skip = [], False
    for c in cmd:
        if skip: shown.append("***"); skip = False; continue
        if c in ("-storepass", "-keypass"): shown.append(c); skip = True; continue
        shown.append("pass:***" if c.startswith("pass:") else c)
    print("+", " ".join(shown))
    subprocess.run(cmd, check=True)

ROOTFS = os.path.join(ANDROID, "app/src/main/assets/ubuntu-base-arm64.tar.gz")
ROOTFS_URL = ("https://cdimage.ubuntu.com/ubuntu-base/releases/24.04/release/"
              "ubuntu-base-24.04.5-base-arm64.tar.gz")
ROOTFS_SHA256 = "a91d5a93010193712d346d761372b7c9db6dfcf093893161c64ca107f05914f2"

def ensure_rootfs():
    """Ubuntu is PREINSTALLED: official arm64 rootfs ships inside the APK.
    Fetched at build time only if missing (keeps the source zip small)."""
    import hashlib, urllib.request
    if not os.path.exists(ROOTFS):
        print("Downloading official Ubuntu 24.04.5 arm64 rootfs for bundling...")
        urllib.request.urlretrieve(ROOTFS_URL, ROOTFS)
    h = hashlib.sha256()
    with open(ROOTFS, "rb") as fh:
        for chunk in iter(lambda: fh.read(1 << 20), b""):
            h.update(chunk)
    assert h.hexdigest() == ROOTFS_SHA256, "rootfs SHA256 mismatch vs cdimage.ubuntu.com"
    print(f"Bundled rootfs OK: {os.path.getsize(ROOTFS)/1048576:.1f} MB, SHA256 verified")

def main():
    ensure_rootfs()
    java_home = os.environ.get("JAVA_HOME", os.path.expanduser("~/workspace/android-toolchain/jdk"))
    android_home = os.environ.get("ANDROID_HOME", os.path.expanduser("~/workspace/android-toolchain/sdk"))
    bt = os.path.join(android_home, "build-tools", "34.0.0")
    android_jar = os.path.join(android_home, "platforms", "android-34", "android.jar")
    os.environ["JAVA_HOME"] = java_home
    os.environ["PATH"] = os.path.join(java_home, "bin") + os.pathsep + os.environ.get("PATH", "")

    if os.path.isdir(BUILD):
        shutil.rmtree(BUILD)
    os.makedirs(BUILD)

    res_zip = os.path.join(BUILD, "res.zip")
    run([os.path.join(bt, "aapt2"), "compile", "--dir",
         os.path.join(ANDROID, "app/src/main/res"), "-o", res_zip])
    gen = os.path.join(BUILD, "gen"); os.makedirs(gen)
    base = os.path.join(BUILD, "base.apk")
    run([os.path.join(bt, "aapt2"), "link", "-o", base, "-I", android_jar,
         "--manifest", os.path.join(ANDROID, "app/src/main/AndroidManifest.xml"),
         "--min-sdk-version", "26", "--target-sdk-version", "28",
         "--version-code", "5", "--version-name", "0.4.1",
         "--java", gen,
         "-0", "gz",
         "-A", os.path.join(ANDROID, "app/src/main/assets"), res_zip])

    classes = os.path.join(BUILD, "classes"); os.makedirs(classes)
    sources = []
    for base_dir in (os.path.join(ANDROID, "app/src/main/java"), gen):
        for dp, _, fns in os.walk(base_dir):
            sources += [os.path.join(dp, f) for f in fns if f.endswith(".java")]
    run([os.path.join(java_home, "bin", "javac"), "--release", "11",
         "-cp", android_jar, "-d", classes] + sources)

    app_jar = os.path.join(BUILD, "app-classes.jar")
    with zipfile.ZipFile(app_jar, "w") as z:
        for dp, _, fns in os.walk(classes):
            for f in fns:
                full = os.path.join(dp, f)
                z.write(full, os.path.relpath(full, classes))

    dex = os.path.join(BUILD, "dex"); os.makedirs(dex)
    run([os.path.join(bt, "d8"), "--lib", android_jar, "--min-api", "26",
         "--output", dex, app_jar])

    unsigned = os.path.join(BUILD, "unsigned.apk")
    shutil.copy(base, unsigned)
    with zipfile.ZipFile(unsigned, "a", zipfile.ZIP_DEFLATED) as z:
        for f in sorted(os.listdir(dex)):
            if f.endswith(".dex"):
                z.write(os.path.join(dex, f), f)
    aligned = os.path.join(BUILD, "aligned.apk")
    run([os.path.join(bt, "zipalign"), "-f", "-p", "4", unsigned, aligned])

    ks = os.path.join(ANDROID, "key.keystore")
    pw_file = os.path.join(ANDROID, "keystore-password.txt")
    if not os.path.exists(ks):
        import secrets
        pw = secrets.token_urlsafe(24)
        with open(pw_file, "w") as fh:
            fh.write(pw)
        os.chmod(pw_file, 0o600)
        run([os.path.join(java_home, "bin", "keytool"), "-genkeypair", "-v",
             "-keystore", ks, "-alias", "astrolinux", "-keyalg", "RSA",
             "-keysize", "2048", "-validity", "10000",
             "-storepass", pw, "-keypass", pw,
             "-dname", "CN=Bilel Jammazi, O=AstroLinux, C=TN"])
    with open(pw_file) as fh:
        pw = fh.read().strip()
    run([os.path.join(bt, "apksigner"), "sign", "--ks", ks,
         "--ks-pass", "pass:" + pw, "--key-pass", "pass:" + pw,
         "--out", OUT, aligned])
    run([os.path.join(bt, "apksigner"), "verify", "--verbose", OUT])
    print(f"\nAPK: {OUT} ({os.path.getsize(OUT)/1024:.0f} KB)")

if __name__ == "__main__":
    main()
