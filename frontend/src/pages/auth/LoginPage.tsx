import { type FormEvent, useEffect, useRef, useState } from "react";
import { Link, useNavigate } from "react-router-dom";
import { ErrorMessage } from "../../components/ErrorMessage";
import { useAuth } from "../../context/AuthContext";
import type { LoginRequest } from "../../types";
import { getApiErrorMessage } from "../../utils/apiError";
import { dashboardPathForRole } from "../../utils/routes";

const initialForm: LoginRequest = {
  email: "",
  password: ""
};

let googleScriptPromise: Promise<void> | null = null;

function loadGoogleIdentityScript(): Promise<void> {
  if (window.google?.accounts.id) return Promise.resolve();
  if (googleScriptPromise) return googleScriptPromise;

  googleScriptPromise = new Promise((resolve, reject) => {
    const existingScript = document.querySelector<HTMLScriptElement>("script[data-google-identity]");
    const script = existingScript ?? document.createElement("script");
    script.async = true;
    script.defer = true;
    script.src = "https://accounts.google.com/gsi/client";
    script.dataset.googleIdentity = "true";
    script.onload = () => resolve();
    script.onerror = () => reject(new Error("Google sign-in could not be loaded."));
    if (!existingScript) document.head.appendChild(script);
  });

  return googleScriptPromise;
}

export function LoginPage() {
  const [form, setForm] = useState<LoginRequest>(initialForm);
  const [error, setError] = useState("");
  const [submitting, setSubmitting] = useState(false);
  const [showPassword, setShowPassword] = useState(false);
  const googleButtonRef = useRef<HTMLDivElement>(null);
  const { auth, isAuthenticated, login, loginWithGoogle } = useAuth();
  const navigate = useNavigate();
  const googleClientId = import.meta.env.VITE_GOOGLE_CLIENT_ID;

  useEffect(() => {
    if (isAuthenticated && auth) {
      navigate(dashboardPathForRole(auth.role), { replace: true });
    }
  }, [auth, isAuthenticated, navigate]);

  useEffect(() => {
    if (!googleClientId || !googleButtonRef.current) return;
    let active = true;

    loadGoogleIdentityScript()
      .then(() => {
        if (!active || !googleButtonRef.current || !window.google) return;
        window.google.accounts.id.initialize({
          client_id: googleClientId,
          callback: ({ credential }) => {
            setError("");
            setSubmitting(true);
            void loginWithGoogle(credential)
              .then((nextAuth) => navigate(dashboardPathForRole(nextAuth.role), { replace: true }))
              .catch((apiError) => setError(getApiErrorMessage(apiError)))
              .finally(() => setSubmitting(false));
          }
        });
        googleButtonRef.current.replaceChildren();
        window.google.accounts.id.renderButton(googleButtonRef.current, {
          type: "standard",
          theme: "outline",
          size: "large",
          text: "continue_with",
          shape: "rectangular",
          width: Math.min(360, googleButtonRef.current.clientWidth)
        });
      })
      .catch((scriptError) => {
        if (active) setError(scriptError instanceof Error ? scriptError.message : "Google sign-in could not be loaded.");
      });

    return () => {
      active = false;
    };
  }, [googleClientId, loginWithGoogle, navigate]);

  function updateField(field: keyof LoginRequest, value: string) {
    setForm((current) => Object.assign({}, current, { [field]: value }));
  }

  async function handleSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    setError("");

    if (!form.email.trim() || !form.password.trim()) {
      setError("Email and password are required.");
      return;
    }

    try {
      setSubmitting(true);
      const nextAuth = await login({
        email: form.email.trim(),
        password: form.password
      });
      navigate(dashboardPathForRole(nextAuth.role), { replace: true });
    } catch (apiError) {
      setError(getApiErrorMessage(apiError));
    } finally {
      setSubmitting(false);
    }
  }

  return (
    <section className="auth-page">
      <div className="auth-panel auth-card">
        <div className="auth-visual">
          <span className="brand-mark auth-brand-mark" aria-hidden="true">M</span>
          <strong>Clinic work, neatly connected.</strong>
          <p>Appointments, encounters, prescriptions, and audit trails in one role-based workspace.</p>
        </div>

        <div className="auth-form-panel">
          <div className="section-heading">
            <p className="eyebrow">Welcome back</p>
            <h1>Login to MedFlow</h1>
            <p>Use your registered email and password to continue.</p>
          </div>

          <ErrorMessage message={error} />

          <form className="form-grid" onSubmit={handleSubmit}>
            <label className="field">
              <span>Email</span>
              <input
                type="email"
                value={form.email}
                onChange={(event) => updateField("email", event.target.value)}
                autoComplete="email"
                required
              />
            </label>

            <label className="field">
              <span>Password</span>
              <div className="password-input-wrap">
                <input
                  type={showPassword ? "text" : "password"}
                  value={form.password}
                  onChange={(event) => updateField("password", event.target.value)}
                  autoComplete="current-password"
                  required
                />
                <button
                  type="button"
                  className="password-visibility-toggle"
                  onClick={() => setShowPassword((visible) => !visible)}
                  aria-label={showPassword ? "Hide password" : "Show password"}
                  aria-pressed={showPassword}
                >
                  {showPassword ? "Hide" : "Show"}
                </button>
              </div>
            </label>

            <button type="submit" className="button button-primary" disabled={submitting}>
              {submitting ? "Logging in" : "Login"}
            </button>
          </form>

          <div className="auth-divider" aria-hidden="true"><span>or continue with</span></div>
          {googleClientId ? (
            <div className={`google-signin${submitting ? " is-disabled" : ""}`} ref={googleButtonRef} />
          ) : (
            <button className="google-signin-unconfigured" type="button" disabled>
              <span className="google-g-mark" aria-hidden="true">G</span>
              Google sign-in setup required
            </button>
          )}

          <p className="auth-switch">
            New patient? <Link to="/register">Create a patient account</Link>
          </p>
        </div>
      </div>
    </section>
  );
}
