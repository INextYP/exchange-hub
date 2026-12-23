import { Navigate, Route, Routes } from "react-router-dom";
import { Layout } from "./components/Layout";
import { NoAccess, RequireAuth, RequireRole } from "./components/RequireRole";
import { useAuth } from "./auth";
import { LoginPage, homeFor } from "./pages/LoginPage";
import { NewTaskPage } from "./pages/NewTaskPage";
import { MyTasksPage } from "./pages/MyTasksPage";
import { TaskCardPage } from "./pages/TaskCardPage";
import { QueuePage } from "./pages/QueuePage";
import { OperatorCardPage } from "./pages/OperatorCardPage";
import { QuarantinePage } from "./pages/QuarantinePage";
import { ReconciliationPage } from "./pages/ReconciliationPage";
import { RegistryPage } from "./pages/RegistryPage";
import { ReportPage } from "./pages/ReportPage";
import { AuditPage } from "./pages/AuditPage";
import { DemoPage } from "./pages/DemoPage";

function Home() {
  const { user } = useAuth();
  return <Navigate to={user ? homeFor(user.role) : "/login"} replace />;
}

export function App() {
  return (
    <Routes>
      <Route path="/login" element={<LoginPage />} />
      <Route element={<RequireAuth />}>
        <Route element={<Layout />}>
          <Route path="/" element={<Home />} />
          <Route element={<RequireRole roles={["INITIATOR"]} />}>
            <Route path="/tasks/new" element={<NewTaskPage />} />
            <Route path="/tasks" element={<MyTasksPage />} />
            <Route path="/tasks/:taskId" element={<TaskCardPage />} />
          </Route>
          <Route element={<RequireRole roles={["OPERATOR"]} />}>
            <Route path="/operator/queue" element={<QueuePage />} />
            <Route path="/operator/quarantine" element={<QuarantinePage />} />
            <Route path="/demo" element={<DemoPage />} />
          </Route>
          <Route element={<RequireRole roles={["OPERATOR", "SUPERVISOR"]} />}>
            <Route path="/operator/tasks/:taskId" element={<OperatorCardPage />} />
            <Route path="/reconciliation" element={<ReconciliationPage />} />
            <Route path="/registry" element={<RegistryPage />} />
          </Route>
          <Route element={<RequireRole roles={["SUPERVISOR"]} />}>
            <Route path="/reports/completion" element={<ReportPage />} />
            <Route path="/audit" element={<AuditPage />} />
          </Route>
          <Route path="*" element={<NoAccess />} />
        </Route>
      </Route>
    </Routes>
  );
}
