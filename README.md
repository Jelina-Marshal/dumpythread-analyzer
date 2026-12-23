# dumpythread-analyzer

## Browser layout tests

With Spring Boot and the Angular dev server running, set `DTA_TEST_BROWSER` to the executable path of an installed Chromium-based browser, then run `npm --prefix client run test:layout`. The test uses `http://127.0.0.1:4200` by default. Set `DTA_TEST_URL` to use a different app origin.

The test uploads synthetic thread dumps and checks the upload tip alignment, filter dialog keyboard focus, thread disclosure markers, prompt preview, and single-page and multi-page navigation. It also checks for horizontal overflow and verifies the header icon's left alignment at desktop, split-screen, and mobile widths.
