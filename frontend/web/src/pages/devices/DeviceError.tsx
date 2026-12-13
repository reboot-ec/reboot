import { ApiError } from '@reboot/api-client';
import { useAuth } from '../../context/AuthContext';
import { Button } from '../../components/atoms/Button';
import { ErrorBanner } from '../../components/molecules/ErrorBanner';

export function DeviceError({ error, retry }: { error: unknown; retry?: () => void }) {
  const { logout } = useAuth();
  if (!error) return null;
  if (error instanceof ApiError && error.status === 401) return <div role="alert">
    Your session has expired. <Button onClick={() => void logout()}>Sign out to sign in again</Button>
  </div>;
  return <>
    <ErrorBanner error={error} />
    {retry && <Button onClick={retry}>Retry</Button>}
  </>;
}
