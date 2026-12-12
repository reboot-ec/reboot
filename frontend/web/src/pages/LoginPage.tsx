import { useState } from 'react';
import type { FormEvent } from 'react';
import { Link, useLocation, useNavigate } from 'react-router-dom';
import { useAuth } from '../context/AuthContext';
import { AuthCard } from '../components/organisms/AuthCard';
import { FormField } from '../components/molecules/FormField';
import { fieldError } from '../components/molecules/ErrorBanner';

export function LoginPage() {
  const { login, sessionError } = useAuth();
  const { state } = useLocation();
  const navigate = useNavigate();
  const [pending, setPending] = useState(false);
  const [error, setError] = useState<unknown>(null);

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const form = new FormData(event.currentTarget);
    setPending(true);
    setError(null);
    try {
      await login({
        usernameOrEmail: String(form.get('usernameOrEmail')).trim(),
        password: String(form.get('password')),
        authProvider: 'LOCAL',
      }, state);
      const from: unknown = state?.from;
      if (typeof from === 'string' && /^\/organizations\/[\da-f-]{36}(?:[?#]|$)/i.test(from)) {
        navigate(from, { replace: true });
      } else {
        navigate('/organizations/mine', { replace: true });
      }
    } catch (failure) {
      setError(failure);
    } finally {
      setPending(false);
    }
  }

  return (
    <AuthCard title="Sign in" submitLabel="Sign in" onSubmit={submit} pending={pending} error={error ?? (!pending && sessionError ? sessionError : null)}
      footer={<Link to="/register">Create account</Link>}>
      <FormField label="Username or email address" name="usernameOrEmail" autoComplete="username" maxLength={255}
        error={fieldError(error, 'usernameOrEmail')} required />
      <FormField label="Password" name="password" type="password" autoComplete="current-password" maxLength={72}
        error={fieldError(error, 'password')} required />
    </AuthCard>
  );
}
