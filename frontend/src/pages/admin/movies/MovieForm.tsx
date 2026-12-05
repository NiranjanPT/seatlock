import { zodResolver } from '@hookform/resolvers/zod';
import { useQuery } from '@tanstack/react-query';
import { Controller, useForm } from 'react-hook-form';
import type { MovieInput } from '../../../api/adminApi';
import { catalogKeys, catalogStaleTime, getMovieFilters } from '../../../api/catalogApi';
import { ProblemType, toProblem } from '../../../api/problem';
import { FormField, TextAreaField } from '../../../components/FormField';
import { applyFieldErrors } from '../../../components/forms';
import { toast } from '../../../components/toastStore';
import { Button } from '../../../components/ui';
import { GenreTagsInput } from './GenreTagsInput';
import {
  DURATION_LOCKED_MESSAGE,
  emptyMovie,
  movieSchema,
  toMovieInput,
  type MovieValues,
} from './movieSchema';

/** CBFC certificates, offered as suggestions; the API accepts any short text. */
const RATINGS = ['U', 'UA', 'UA 7+', 'UA 13+', 'UA 16+', 'A', 'S'];

const FIELDS = [
  'title',
  'description',
  'language',
  'genres',
  'durationMinutes',
  'rating',
  'releaseDate',
] as const;

/**
 * Create or edit a movie. `durationLocked` makes the duration read-only (not `disabled`: a read-only field is still
 * submitted, focusable and read out). A 409 duration-locked from the server lands on the field too.
 */
export function MovieForm({
  initial = emptyMovie,
  durationLocked = false,
  submitLabel,
  onSave,
  onDurationLocked,
}: {
  initial?: MovieValues;
  durationLocked?: boolean;
  submitLabel: string;
  onSave: (input: MovieInput) => Promise<unknown>;
  onDurationLocked?: () => void;
}) {
  const filters = useQuery({
    queryKey: catalogKeys.filters(),
    queryFn: getMovieFilters,
    staleTime: catalogStaleTime.filters,
    meta: { silent: true }, // suggestions only: the form works without them
  });
  const {
    register,
    control,
    handleSubmit,
    setError,
    formState: { errors, isSubmitting },
  } = useForm<MovieValues>({ resolver: zodResolver(movieSchema), defaultValues: initial });

  const onSubmit = async (values: MovieValues) => {
    try {
      await onSave(toMovieInput(values));
    } catch (error) {
      const problem = toProblem(error);
      if (problem.type === ProblemType.durationLocked) {
        setError('durationMinutes', { type: 'server', message: DURATION_LOCKED_MESSAGE });
        onDurationLocked?.();
      } else if (!applyFieldErrors(problem, setError, FIELDS)) {
        toast.problem(problem);
      }
    }
  };

  return (
    <form noValidate onSubmit={(e) => void handleSubmit(onSubmit)(e)} className="space-y-4">
      <FormField label="Title" registration={register('title')} error={errors.title} autoComplete="off" />
      <TextAreaField
        label="Description"
        registration={register('description')}
        error={errors.description}
        hint="Optional"
      />
      <div className="grid gap-4 sm:grid-cols-2">
        <FormField
          label="Language"
          registration={register('language')}
          error={errors.language}
          list="movie-languages"
          autoComplete="off"
        />
        <datalist id="movie-languages">
          {filters.data?.languages.map((language) => (
            <option key={language} value={language} />
          ))}
        </datalist>
        <Controller
          control={control}
          name="genres"
          render={({ field, fieldState }) => (
            <GenreTagsInput
              value={field.value}
              onChange={field.onChange}
              onBlur={field.onBlur}
              suggestions={filters.data?.genres}
              error={fieldState.error?.message ?? fieldState.error?.root?.message}
            />
          )}
        />
      </div>
      <div className="grid gap-4 sm:grid-cols-3">
        <FormField
          label="Duration (minutes)"
          type="number"
          inputMode="numeric"
          min={1}
          max={600}
          registration={register('durationMinutes')}
          error={errors.durationMinutes}
          readOnly={durationLocked}
          aria-readonly={durationLocked || undefined}
          hint={durationLocked ? DURATION_LOCKED_MESSAGE : '1 to 600'}
        />
        <FormField
          label="Release date"
          type="date"
          registration={register('releaseDate')}
          error={errors.releaseDate}
          hint="Optional"
        />
        <FormField
          label="Rating"
          registration={register('rating')}
          error={errors.rating}
          list="movie-ratings"
          hint="Optional, e.g. UA"
          autoComplete="off"
        />
        <datalist id="movie-ratings">
          {RATINGS.map((rating) => (
            <option key={rating} value={rating} />
          ))}
        </datalist>
      </div>
      <Button type="submit" loading={isSubmitting}>
        {submitLabel}
      </Button>
    </form>
  );
}
