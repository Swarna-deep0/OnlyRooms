(() => {
    "use strict";

    const $ = id => document.getElementById(id);

    const API = Object.freeze({
        requestOtp: "/api/auth/forgot-password/request-otp",
        reset: "/api/auth/forgot-password/reset"
    });

    // Only explicitly permitted return destinations.
    const destinations = new Map([
        ["admin", "/admin.html"],
        ["landlord", "/dashboard"],
        ["user", "/"]
    ]);

    const from = new URLSearchParams(
        window.location.search
    ).get("from");

    const returnPath = destinations.get(from) || "/";

    $("returnLink").href = returnPath;
    $("successLink").href = returnPath;

    let email = "";
    let busy = false;
    let completed = false;
    let resendAvailableAt = 0;

    const controller = new AbortController();

    function message(text, error = false) {
        $("recoveryMessage").textContent = text;
        $("recoveryMessage").classList.toggle(
            "error", error
        );
    }

    function syncControls() {
        $("sendOtp").disabled = busy || completed;
        $("resetPassword").disabled = busy || completed;
        $("changeEmail").disabled = busy || completed;

        const seconds = Math.max(
            0,
            Math.ceil(
                (resendAvailableAt - Date.now()) / 1000
            )
        );

        $("resendOtp").disabled =
            busy || completed || seconds > 0;

        $("resendOtp").textContent = seconds > 0
            ? "Resend in " + seconds + "s"
            : "Resend OTP";
    }

    async function post(path, payload) {
        return fetch(path, {
            method: "POST",
            headers: {
                "Content-Type": "application/json",
                "Accept": "application/json"
            },
            body: JSON.stringify(payload),
            credentials: "omit",
            cache: "no-store",
            redirect: "error",
            signal: AbortSignal.any([
                controller.signal,
                AbortSignal.timeout(15000)
            ])
        });
    }

    async function requestOtp() {
        if (busy || completed) return;

        busy = true;

        // Client-side cooldown is only a usability measure.
        // The existing backend remains authoritative.
        resendAvailableAt = Date.now() + 60000;

        syncControls();
        message("Processing your recovery request...");

        try {
            const response = await post(
                API.requestOtp,
                { email }
            );

            if (!response.ok) {
                throw new Error("Request unsuccessful");
            }

            $("requestForm").hidden = true;
            $("resetForm").hidden = false;
            $("confirmedEmail").value = email;
            $("otp").value = "";

            // Do not disclose whether an account exists.
            message(
                "If a verified account exists for this email, " +
                "a password reset OTP has been sent."
            );

            $("otp").focus();

        } catch (error) {
            if (!controller.signal.aborted) {
                message(
                    "Unable to process the recovery request. " +
                    "Please try again later.",
                    true
                );
            }
        } finally {
            busy = false;
            syncControls();
        }
    }

    $("requestForm").addEventListener(
        "submit",
        event => {
            event.preventDefault();

            if (busy || completed) return;

            email = $("recoveryEmail")
                .value.trim().toLowerCase();

            if (!email) {
                message("Enter your registered email.", true);
                return;
            }

            void requestOtp();
        }
    );

    $("resendOtp").addEventListener("click", () => {
        if (!busy && !completed &&
            Date.now() >= resendAvailableAt) {
            void requestOtp();
        }
    });

    $("changeEmail").addEventListener("click", () => {
        if (busy || completed) return;

        $("resetForm").reset();
        $("resetForm").hidden = true;
        $("requestForm").hidden = false;
        $("recoveryEmail").focus();

        email = "";
        message("");
    });

    $("resetForm").addEventListener(
        "submit",
        async event => {
            event.preventDefault();

            if (busy || completed || !email) return;

            const otp = $("otp").value.trim();

            const newPassword =
                $("newPassword").value;

            const confirmPassword =
                $("confirmPassword").value;

            if (!/^[0-9]{6}$/.test(otp)) {
                message("Enter the six-digit OTP.", true);
                return;
            }

            if (!newPassword ||
                newPassword !== confirmPassword) {
                message(
                    "The passwords must match.",
                    true
                );
                return;
            }

            if (new TextEncoder().encode(
                    newPassword
                ).length > 72) {
                message(
                    "Password must not exceed 72 UTF-8 bytes.",
                    true
                );
                return;
            }

            busy = true;
            syncControls();
            message("Resetting your password...");

            try {
                const response = await post(
                    API.reset,
                    {
                        email,
                        otp,
                        newPassword,
                        confirmPassword
                    }
                );

                if (!response.ok) {
                    if (response.status === 429) {
                        message(
                            "Too many attempts. Request a new OTP " +
                            "after the permitted waiting period.",
                            true
                        );
                    } else {
                        message(
                            "Password reset unsuccessful. Check the OTP, " +
                            "its expiry and the password requirements.",
                            true
                        );
                    }
                    return;
                }

                completed = true;
                email = "";

                $("resetForm").reset();
                $("requestForm").reset();

                $("resetForm").hidden = true;
                $("requestForm").hidden = true;
                $("successView").hidden = false;
                $("returnLink").hidden = true;

                message("");

                $("successLink").focus();

            } catch (error) {
                if (!controller.signal.aborted) {
                    message(
                        "The result could not be confirmed. " +
                        "Try signing in with your new password " +
                        "before requesting another OTP.",
                        true
                    );
                }
            } finally {
                $("newPassword").value = "";
                $("confirmPassword").value = "";

                busy = false;
                syncControls();
            }
        }
    );

    const timer = setInterval(syncControls, 1000);

    window.addEventListener("pagehide", () => {
        controller.abort();
        clearInterval(timer);

        $("resetForm").reset();
        $("requestForm").reset();

        email = "";
    });

    window.addEventListener("pageshow", event => {
        if (event.persisted) {
            window.location.reload();
        }
    });

    syncControls();
})();
