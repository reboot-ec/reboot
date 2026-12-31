import { useState } from 'react';
import { Link, NavLink, useLocation } from 'react-router-dom';
import { useAuth } from '../../context/AuthContext';
import { Button } from '../atoms/Button';
import { ErrorBanner } from '../molecules/ErrorBanner';

export function Navbar() {
  const { user, logout, loading, profileType, profilePath, organizationId, organizationStatus, organizationPending, organizationError } = useAuth();
  const representative = profileType === 'ORG_REPRESENTATIVE';
  const { pathname, search } = useLocation();
  const [pending, setPending] = useState(false);
  const [error, setError] = useState<unknown>(null);

  async function signOut() {
    setPending(true);
    setError(null);
    try {
      await logout();
    } catch (failure) {
      setError(failure);
    } finally {
      setPending(false);
    }
  }

  return (
    <header className="site-header">
      <nav className="container nav" aria-label="Main navigation">
        <Link className="brand" to={profileType === 'CITIZEN' ? '/dashboard' : organizationStatus === 'ACTIVE' ? '/org-dashboard' : '/organizations'}>REBOOT</Link>
        <div className="nav-links">
          {profileType === 'CITIZEN' && <NavLink to="/dashboard">Home</NavLink>}
          {representative && !organizationPending && !organizationError &&
            (organizationId
              ? <NavLink to={organizationStatus === 'ACTIVE' ? '/org-dashboard' : `/organizations/${organizationId}`}>Overview</NavLink>
              : <NavLink to="/organizations/new">Register organization</NavLink>)}
          {representative && <NavLink to="/organizations/mine">My organizations</NavLink>}
          {profileType === 'CITIZEN' && <NavLink to="/devices">My devices</NavLink>}
          {user && <NavLink to="/repairs">Repairs</NavLink>}
          {user && <NavLink to="/donations">Donations</NavLink>}
          {user && <NavLink to="/recycling">Recycling</NavLink>}
          <NavLink end to="/publications">Explore</NavLink>
          {profileType === 'CITIZEN' && <NavLink to="/publications/mine">My publications</NavLink>}
          <NavLink end to="/organizations">Directory</NavLink>
        </div>
        {user ? (
          <div className="nav-account">
            {profilePath
              ? <Link className="nav-user" to={profilePath}>{user.fullName} <small>{user.email}</small></Link>
              : <span className="nav-user">{user.fullName} <small>{user.email}</small></span>}
            <Button className="quiet-button" disabled={pending} onClick={signOut}>Sign out</Button>
          </div>
        ) : !loading && <Link to="/login" state={{ from: pathname + search }}>Sign in</Link>}
      </nav>
      <ErrorBanner error={error} />
    </header>
  );
}
