# TMF Admin — Android app

WebView wrapper around the TMF (The Men's Fashion) admin panel:
https://tmf-admin-clean.pages.dev

- Package: `com.themensfashion.admin`
- Live data: same Supabase backend (`tmf-store`) as the website, so the
  app always shows live orders, products and customers.
- Login is Supabase Auth + TOTP authenticator app, exactly like the web
  admin. Sessions persist via WebView localStorage.
- Product photo uploads work through the file chooser.
- Fingerprint app lock (v1.0.1): after the first sign-in the app offers
  to unlock with a fingerprint. Once enabled, a native BiometricPrompt
  appears on every app launch before the admin loads; cancelling it
  falls back to the web login. Fingerprint data never leaves the phone.
  (A plain WebView cannot reliably do the website's WebAuthn unlock, so
  the lock is native, not the web one.)
- Push notifications (FCM): planned for v1.1. The `TMFAdmin`
  JavaScript bridge is already in place (`getPushToken()` returns ""
  until FCM is wired).

## Build

Release APK is built by GitHub Actions (`.github/workflows/build.yml`)
on every push to `main`. Signing uses the release keystore whose base64
and passwords live in Actions secrets (`KEYSTORE_BASE64`,
`KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`). The keystore itself
is never committed.
