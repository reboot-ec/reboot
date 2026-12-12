import { Outlet, useLocation } from 'react-router-dom';
import { Navbar } from '../organisms/Navbar';
import '../../styles/organization.css';

export function DashboardLayout() {
  const { pathname } = useLocation();
  const organization = pathname === '/org-dashboard' || pathname.startsWith('/organizations');
  return <div className={organization ? 'organization-workspace' : undefined}>
    <Navbar />
    <main className="container dashboard workspace-main"><Outlet /></main>
  </div>;
}
