import { Navigate, Outlet } from 'react-router-dom';
import { useAuth } from '../../context/AuthContext';
import { Spinner } from '../atoms/Spinner';
import { IdentityFrame } from './IdentityFrame';

export function AuthLayout() {
  const { user, loading } = useAuth();
  if (user) return <Navigate replace to="/organizations/mine" />;

  return <IdentityFrame>{loading ? <Spinner /> : <Outlet />}</IdentityFrame>;
}
