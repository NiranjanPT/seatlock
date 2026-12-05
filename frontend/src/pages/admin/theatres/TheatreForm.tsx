import { zodResolver } from '@hookform/resolvers/zod';
import { useForm } from 'react-hook-form';
import type { TheatreInput } from '../../../api/adminApi';
import { toProblem } from '../../../api/problem';
import { FormField } from '../../../components/FormField';
import { applyFieldErrors } from '../../../components/forms';
import { toast } from '../../../components/toastStore';
import { Button } from '../../../components/ui';
import { theatreSchema, type TheatreValues } from './theatreSchema';

/** Name, city, address. `onSave` throws the API error; field errors from the server land on the fields. */
export function TheatreForm({
  initial,
  submitLabel,
  onSave,
}: {
  initial?: TheatreInput;
  submitLabel: string;
  onSave: (values: TheatreInput) => Promise<unknown>;
}) {
  const {
    register,
    handleSubmit,
    setError,
    formState: { errors, isSubmitting },
  } = useForm<TheatreValues>({
    resolver: zodResolver(theatreSchema),
    defaultValues: initial ?? { name: '', city: '', address: '' },
  });

  const onSubmit = async (values: TheatreValues) => {
    try {
      await onSave(values);
    } catch (error) {
      const problem = toProblem(error);
      if (!applyFieldErrors(problem, setError, ['name', 'city', 'address'])) toast.problem(problem);
    }
  };

  return (
    <form noValidate onSubmit={(e) => void handleSubmit(onSubmit)(e)} className="space-y-4">
      <FormField label="Name" registration={register('name')} error={errors.name} autoComplete="off" />
      <div className="grid gap-4 sm:grid-cols-2">
        <FormField
          label="City"
          registration={register('city')}
          error={errors.city}
          autoComplete="address-level2"
        />
        <FormField
          label="Address"
          registration={register('address')}
          error={errors.address}
          autoComplete="street-address"
        />
      </div>
      <Button type="submit" loading={isSubmitting}>
        {submitLabel}
      </Button>
    </form>
  );
}
