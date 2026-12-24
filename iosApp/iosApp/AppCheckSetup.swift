import ComposeApp
import FirebaseAppCheck
import FirebaseCore

/// Verifies that the app is genuine with Firebase App Check, to load the protected sector images.
enum AppCheckSetup {
    /// Does nothing if the app was built without GoogleService-Info.plist, so images are downloaded without verification.
    static func configure() {
        guard Bundle.main.path(forResource: "GoogleService-Info", ofType: "plist") != nil else { return }

        // The provider must be set before configuring Firebase
        #if DEBUG
        // Prints a token to the log, which has to be registered in the Firebase console
        AppCheck.setAppCheckProviderFactory(AppCheckDebugProviderFactory())
        #else
        AppCheck.setAppCheckProviderFactory(AppAttestProviderFactory())
        #endif
        FirebaseApp.configure()

        AppCheck_iosKt.setupProtectedImages(provider: TokenProvider())
    }
}

/// App Attest is available on every iOS version the app supports, but not on the simulator.
private final class AppAttestProviderFactory: NSObject, AppCheckProviderFactory {
    func createProvider(with app: FirebaseApp) -> AppCheckProvider? {
        AppAttestProvider(app: app)
    }
}

private final class TokenProvider: AppCheckTokenProvider {
    func token(forceRefresh: Bool, completion: AppCheckTokenCompletion) {
        AppCheck.appCheck().token(forcingRefresh: forceRefresh) { token, error in
            if let error = error {
                NSLog("Could not get an App Check token: %@", error.localizedDescription)
            }
            completion.done(token: token?.token)
        }
    }
}
