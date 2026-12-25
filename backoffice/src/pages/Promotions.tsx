import { useQuery } from "@tanstack/react-query";
import { Link } from "react-router";
import { answer, api } from "../api/client";
import type { RunningPromotion } from "../api/office";
import { useChange } from "../ui/Form";
import { ErrorMessage, Loaded } from "../ui/Loaded";
import { Page } from "../ui/Page";
import { Table } from "../ui/Table";
import { formatCents, formatRate } from "../values/money";

const termsOf = ({ rateMillionths, groupSize, groupPriceCents }: RunningPromotion) =>
  rateMillionths === undefined
    ? `${groupSize} for ${formatCents(groupPriceCents ?? 0)}`
    : `${formatRate(rateMillionths)} off`;

export function Promotions() {
  const promotions = useQuery({ queryKey: ["promotions"], queryFn: () => answer(api.GET("/promotions")) });
  const end = useChange(
    (promotionId: string) => answer(api.DELETE("/promotions/{promotionId}", { params: { path: { promotionId } } })),
    { refreshes: [["promotions"]] },
  );
  return (
    <Page title="Promotions">
      <p>
        What runs now, in all stores. Start one from <Link to="/products">the products</Link>.
      </p>
      <div role="alert">
        <ErrorMessage error={end.error} />
      </div>
      <Loaded query={promotions}>
        {(rows) => (
          <Table
            caption="Running promotions"
            rows={rows}
            rowKey={(row) => row.promotionId}
            empty="No promotion is running."
            columns={[
              { head: "Product", cell: (row) => row.productName },
              { head: "Name on the receipt", cell: (row) => row.name },
              { head: "Terms", cell: termsOf },
              {
                head: "Actions",
                cell: (row) => (
                  <button
                    type="button"
                    aria-label={`End: ${row.name} for ${row.productName}`}
                    disabled={end.isPending}
                    onClick={() => end.mutate(row.promotionId)}
                  >
                    End
                  </button>
                ),
              },
            ]}
          />
        )}
      </Loaded>
    </Page>
  );
}
