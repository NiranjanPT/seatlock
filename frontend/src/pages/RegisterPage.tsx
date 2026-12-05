import { zodResolver } from '@hookform/resolvers/zod';
import { useForm } from 'react-hook-form';
import { Link, Navigate, useNavigate, useSearchParams } from 'react-router';
import { login, register as registerAccount } from '../api/authApi';
import { ProblemType, toProblem } from '../api/problem';
import { useAuthStore } from '../auth/authStore';
import { safeNext } from '../auth/redirect';
import { registerSchema, type RegisterValues } from '../auth/schemas';
import { applyFieldErrors } from '../components/forms';
import { FormField } from '../components/FormField';
import { toast } from '../components/toastStore';
import { Button } from '../components/ui';
import { AuthCard, FormAlert } from './AuthCard';

export function RegisterPage() {
  const [params] = useSearchParams();
  const next = safeNext(params.get('next'));
  const navigate = useNavigate();
  const status = useAuthStore((s) => s.status);
  const {
    register,
    handleSubmit,
    setError,
    formState: { errors, isSubmitting },
  } = useForm<RegisterValues>({ resolver: zodResolver(registerSchema) });

  const onSubmit = async (values: RegisterValues) => {
    try {
      await registerAccount(values);
    } catch (error) {
      const problem = toProblem(error);
      if (problem.type === ProblemType.emailAlreadyRegistered) {
        setError('email', { type: 'server', message: 'An account with this email already exists.' });
      } else if (!applyFieldErrors(problem, setError, ['name', 'email', 'password'])) {
        toast.problem(problem);
      }
      return;
    }
    // The account exists now; log straight in so the user does not type the password twice
    try {
      await login({ email: values.email, password: values.password });
      toast.success(`Welcome, ${values.name}!`);
      await navigate(next, { replace: true });
    } catch (error) {
      toast.problem(toProblem(error));
      await navigate('/login', { replace: true });
    }
  };

  if (status === 'authenticated' && !isSubmitting) return <Navigate to={next} replace />;

  return (
    <AuthCard
      title="Create your account"
      footer={
        <>
          Already have an account?{' '}
          <Link
            to={`/login${params.size ? `?${params.toString()}` : ''}`}
            className="text-brand-700 font-semibold"
          >
            Log in
          </Link>
        </>
      }
    >
      <form noValidate onSubmit={(e) => void handleSubmit(onSubmit)(e)} className="space-y-4">
        {errors.root?.message && <FormAlert>{errors.root.message}</FormAlert>}
        <FormField label="Name" autoComplete="name" registration={register('name')} error={errors.name} />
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
          autoComplete="new-password"
          hint="At least 8 characters."
          registration={register('password')}
          error={errors.password}
        />
        <Button type="submit" loading={isSubmitting} className="w-full">
          Create account
        </Button>
      </form>
    </AuthCard>
  );
}
