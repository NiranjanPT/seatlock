import { zodResolver } from '@hookform/resolvers/zod';
import { useForm } from 'react-hook-form';
import { Link, Navigate, useNavigate, useSearchParams } from 'react-router';
import { login } from '../api/authApi';
import { ProblemType, toProblem } from '../api/problem';
import { useAuthStore } from '../auth/authStore';
import { safeNext } from '../auth/redirect';
import { loginSchema, type LoginValues } from '../auth/schemas';
import { applyFieldErrors } from '../components/forms';
import { FormField } from '../components/FormField';
import { toast } from '../components/toastStore';
import { Button } from '../components/ui';
import { AuthCard, FormAlert } from './AuthCard';

export function LoginPage() {
  const [params] = useSearchParams();
  const next = safeNext(params.get('next'));
  const navigate = useNavigate();
  const status = useAuthStore((s) => s.status);
  const {
    register,
    handleSubmit,
    setError,
    formState: { errors, isSubmitting },
  } = useForm<LoginValues>({ resolver: zodResolver(loginSchema) });

  const onSubmit = async (values: LoginValues) => {
    try {
      await login(values);
      await navigate(next, { replace: true });
    } catch (error) {
      const problem = toProblem(error);
      if (problem.type === ProblemType.invalidCredentials) {
        setError('root', { message: 'Wrong email or password.' });
      } else if (!applyFieldErrors(problem, setError, ['email', 'password'])) {
        toast.problem(problem);
      }
    }
  };

  // Already logged in (e.g. the session was restored): nothing to do here
  if (status === 'authenticated' && !isSubmitting) return <Navigate to={next} replace />;

  return (
    <AuthCard
      title="Log in"
      footer={
        <>
          New to SeatLock?{' '}
          <Link
            to={`/register${params.size ? `?${params.toString()}` : ''}`}
            className="text-brand-700 font-semibold"
          >
            Create an account
          </Link>
        </>
      }
    >
      <form noValidate onSubmit={(e) => void handleSubmit(onSubmit)(e)} className="space-y-4">
        {errors.root?.message && <FormAlert>{errors.root.message}</FormAlert>}
        <FormField
          label="Email"
          type="email"
          autoComplete="email"
          registration={register('email')}
          error={errors.email}
        />
        <FormField
          label="Password"
          type="password"
          autoComplete="current-password"
          registration={register('password')}
          error={errors.password}
        />
        <Button type="submit" loading={isSubmitting} className="w-full">
          Log in
        </Button>
      </form>
    </AuthCard>
  );
}
