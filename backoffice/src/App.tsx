import { useQuery, useQueryClient } from "@tanstack/react-query";
import { NavLink, Route, Routes } from "react-router";
import { answer, api } from "./api/client";
import type { CurrentUser } from "./api/office";
import { sessionQuery } from "./api/queries";
import { Customers } from "./pages/Customers";
import { Discrepancies, openCountQuery } from "./pages/Discrepancies";
import { InvitationPage } from "./pages/InvitationPage";
import { Overview } from "./pages/Overview";
import { Products } from "./pages/Products";
import { Promotions } from "./pages/Promotions";
import { SalePage } from "./pages/SalePage";
import { Sales } from "./pages/Sales";
import { SalesTax } from "./pages/SalesTax";
import { Settlements } from "./pages/Settlements";
import { Shifts } from "./pages/Shifts";
import { SignIn } from "./pages/SignIn";
import { Stores } from "./pages/Stores";
import { Taxes } from "./pages/Taxes";
import { Users } from "./pages/Users";
import { useChange } from "./ui/Form";
import { Loaded } from "./ui/Loaded";
import { Page } from "./ui/Page";

export function App() {
  return (
    <Routes>
      <Route path="/invitation/:token" element={<InvitationPage />} />
      <Route path="*" element={<SignedIn />} />
    </Routes>
  );
}

function SignedIn() {
  const session = useQuery(sessionQuery);
  return <Loaded query={session}>{(user) => (user ? <Office user={user} /> : <SignIn />)}</Loaded>;
}

function Office({ user }: { user: CurrentUser }) {
  const isOwner = user.role === "OWNER";
  return (
    <div className="office">
      <a className="skip" href="#content">
        Skip to the content
      </a>
      <Navigation user={user} />
      <main id="content">
        <Routes>
          <Route path="/" element={<Overview />} />
          <Route path="/sales" element={<Sales />} />
          <Route path="/sales/:saleId" element={<SalePage />} />
          <Route path="/shifts" element={<Shifts />} />
          <Route path="/products" element={<Products />} />
          <Route path="/promotions" element={<Promotions />} />
          <Route path="/stores" element={<Stores isOwner={isOwner} />} />
          <Route path="/stores/:storeId/taxes" element={<Taxes isOwner={isOwner} />} />
          <Route path="/discrepancies" element={<Discrepancies />} />
          <Route path="/settlements" element={<Settlements />} />
          <Route path="/sales-tax" element={<SalesTax />} />
          <Route path="/customers" element={<Customers isOwner={isOwner} />} />
          <Route path="/users" element={<Users me={user} />} />
          <Route
            path="*"
            element={
              <Page title="No such page">
                <p>This address leads nowhere. The menu has everything there is.</p>
              </Page>
            }
          />
        </Routes>
      </main>
    </div>
  );
}

function Navigation({ user }: { user: CurrentUser }) {
  const queries = useQueryClient();
  const openCount = useQuery(openCountQuery).data ?? 0;
  const signOut = useChange(() => answer(api.DELETE("/session")), {
    refreshes: [],
    // Whoever signs in next at this computer finds nothing of the one before. The session itself stays, because the
    // frame around this page waits for it to change.
    done: () => {
      queries.setQueryData(sessionQuery.queryKey, null);
      queries.removeQueries({ predicate: ({ queryKey }) => queryKey !== sessionQuery.queryKey });
    },
  });
  return (
    <nav aria-label="Main">
      <strong className="merchant">{user.merchantName}</strong>
      <NavLink to="/">Overview</NavLink>
      <NavLink to="/sales">Sales</NavLink>
      <NavLink to="/shifts">Shifts</NavLink>
      <NavLink to="/stores">Stores</NavLink>
      <span className="group">Catalog</span>
      <NavLink to="/products">Products</NavLink>
      <NavLink to="/promotions">Promotions</NavLink>
      <span className="group">Accounts</span>
      <NavLink to="/discrepancies">
        Discrepancies{" "}
        {openCount > 0 && (
          <span className="count">
            {openCount}
            <span className="for-readers"> open</span>
          </span>
        )}
      </NavLink>
      <NavLink to="/settlements">Settlements</NavLink>
      <NavLink to="/sales-tax">Sales tax</NavLink>
      <span className="group">People</span>
      <NavLink to="/customers">Customers</NavLink>
      {user.role === "OWNER" && <NavLink to="/users">Users</NavLink>}
      <div className="me">
        <span>{user.name}</span>
        <button type="button" disabled={signOut.isPending} onClick={() => signOut.mutate(undefined)}>
          Sign out
        </button>
      </div>
    </nav>
  );
}
