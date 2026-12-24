import { NavLink, Navigate, Route, Routes } from 'react-router-dom';
import { ChangePasswordPage, LoginPage, useAuth } from './auth';
import { Loading } from './components/ui';
import CataloguePage from './pages/Catalogue';
import DashboardPage from './pages/Dashboard';
import PosPage from './pages/Pos';
import TablesPage from './pages/Tables';
import StockPage from './pages/Stock';
import PurchasingPage from './pages/Purchasing';
import StockOpsPage from './pages/StockOps';
import BuyerPage from './pages/Buyer';
import AdminPage from './pages/Admin';
import SetupPage from './pages/Setup';
import ReturnsPage from './pages/Returns';
import InvoicesPage from './pages/Invoices';
import AccountPage from './pages/Account';
import ImportPage from './pages/Import';
import UsersPage from './pages/Users';
import AccountingPage from './pages/Accounting';
import PricingPage from './pages/Pricing';
import ReportsPage from './pages/Reports';
import LabelsPage from './pages/Labels';

const NAV: { to: string; label: string; perm: string }[] = [
  { to: '/', label: 'Dashboard', perm: 'insights.owner' },
  { to: '/pos', label: 'Counter', perm: 'sale.create' },
  { to: '/tables', label: 'Tables', perm: 'kot.use|kot.kitchen|kot.manage' },
  { to: '/invoices', label: 'Invoices', perm: 'sale.read' },
  { to: '/returns', label: 'Returns', perm: 'sale.return' },
  { to: '/catalogue', label: 'Catalogue', perm: 'catalogue.read' },
  { to: '/stock', label: 'Stock', perm: 'inventory.read' },
  { to: '/stock-ops', label: 'Transfers & counts', perm: 'transfer.read' },
  { to: '/purchasing', label: 'Purchasing', perm: 'purchase.read' },
  { to: '/pricing', label: 'Offers', perm: 'pricing.read' },
  { to: '/labels', label: 'Labels', perm: 'label.print' },
  { to: '/reports', label: 'Reports', perm: 'report.read' },
  { to: '/accounting', label: 'Books', perm: 'accounting.read' },
  { to: '/buyer', label: 'Buyer', perm: 'insights.buyer' },
  { to: '/import', label: 'Import', perm: 'catalogue.write|customer.manage|supplier.manage|inventory.opening|accounting.post' },
  { to: '/users', label: 'Users', perm: 'user.read' },
  { to: '/setup', label: 'Setup', perm: 'till.manage|supplier.manage|customer.manage|settings.manage|location.manage' },
  { to: '/admin', label: 'Admin', perm: 'integration.read' },
];

export default function App() {
  const { me, ready, can, signOut } = useAuth();
  if (!ready) return <main className="center"><Loading /></main>;
  if (!me) return <LoginPage />;
  if (me.mustChangePassword) return <ChangePasswordPage />;
  const visible = NAV.filter((n) => n.perm.split('|').some(can) && (n.to !== '/tables' || me?.restaurantEnabled));
  const home = visible[0]?.to ?? '/';
  return (
    <div className="shell">
      <nav aria-label="Main">
        <strong className="brand">Retail</strong>
        {visible.map((n) => <NavLink key={n.to} to={n.to} end={n.to === '/'}>{n.label}</NavLink>)}
        <span className="spacer" />
        <NavLink to="/account" className="who">{me.displayName}</NavLink>
        <button onClick={() => void signOut()}>Sign out</button>
      </nav>
      <main>
        <Routes>
          <Route path="/" element={can('insights.owner') ? <DashboardPage /> : <Navigate to={home} replace />} />
          <Route path="/pos" element={<PosPage />} />
          <Route path="/tables" element={<TablesPage />} />
          <Route path="/account" element={<AccountPage />} />
          <Route path="/returns" element={<ReturnsPage />} />
          <Route path="/invoices" element={<InvoicesPage />} />
          <Route path="/catalogue" element={<CataloguePage />} />
          <Route path="/stock" element={<StockPage />} />
          <Route path="/stock-ops" element={<StockOpsPage />} />
          <Route path="/purchasing" element={<PurchasingPage />} />
          <Route path="/pricing" element={<PricingPage />} />
          <Route path="/labels" element={<LabelsPage />} />
          <Route path="/reports" element={<ReportsPage />} />
          <Route path="/accounting" element={<AccountingPage />} />
          <Route path="/buyer" element={<BuyerPage />} />
          <Route path="/import" element={<ImportPage />} />
          <Route path="/users" element={<UsersPage />} />
          <Route path="/setup" element={<SetupPage />} />
          <Route path="/admin" element={<AdminPage />} />
          <Route path="*" element={<p>That page does not exist.</p>} />
        </Routes>
      </main>
    </div>
  );
}
