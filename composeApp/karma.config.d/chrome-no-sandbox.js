// Web tests run in headless Chrome. CI jobs run as root inside containers, where Chrome only starts without its
// sandbox. Tests don't load untrusted content, so it's safe to disable it everywhere.
config.set({
    browsers: ["ChromeHeadlessNoSandbox"],
    customLaunchers: {
        ChromeHeadlessNoSandbox: {
            base: "ChromeHeadless",
            flags: ["--no-sandbox", "--disable-dev-shm-usage"],
        },
    },
});
