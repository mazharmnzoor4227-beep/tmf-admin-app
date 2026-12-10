# TMF Admin — Android app

WebView wrapper around the TMF (The Men's Fashion) admin panel:
https://tmf-admin-clean.pages.dev

- Package: `com.themensfashion.admin`
- Live data: same Supabase backend (`tmf-store`) as the website, so the
  app always shows live orders, products and customers.
- Login is Supabase Auth + TOTP authenticator app, exactly like the web
  admin. Sessions persist via WebView localStorage.
- Product photo uploads work through the file chooser.
- Push notifications (FCM): planned for v1.1. The `TMFAdmin`
  JavaScript bridge is already in place (`getPushToken()` returns ""
  until FCM is wired).

## Build

Release APK is built by GitHub Actions (`.github/workflows/build.yml`)
on every push to `main`. Signing uses the release keystore whose base64
and passwords live in Actions secrets (`KEYSTORE_BASE64`,
`KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`). The keystore itself
is never committed.
