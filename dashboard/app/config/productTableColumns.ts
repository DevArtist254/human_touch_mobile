import type { TableColumn } from "@nuxt/ui";
import type { ProductTableRow } from "~/types/ProductTableRow";
import { useSortableHeader } from "~/composables/useSortableHeader";
import type { SortBy, SortDir } from "~/types/Table";
import {
  formatCatalogKes,
  type AssetSystemCatalogRow,
  type AssetTemplateCatalogRow,
  type BomComponentCatalogRow,
} from "~/utils/assetSystemsCatalog";

export function getAssetBuildColumns({
  sortBy,
  sortDir,
  components,
  onOpenChannel,
  onOpenBuilder,
  onOpenAnalytics,
  onOpenQrSticker,
}: {
  sortBy: Ref<SortBy>;
  sortDir: Ref<SortDir>;
  components: unknown[];
  onOpenChannel: (channelHandle: string) => void;
  onOpenBuilder: (row: AssetSystemCatalogRow) => void;
  onOpenAnalytics?: (row: AssetSystemCatalogRow) => void;
  onOpenQrSticker?: (row: AssetSystemCatalogRow) => void;
}): TableColumn<AssetSystemCatalogRow>[] {
  const [UButton, UBadge] = components;
  const { renderSortableHeader } = useSortableHeader(UButton!, sortBy, sortDir);

  return [
    {
      accessorKey: "asset_id",
      header: ({ column }) => renderSortableHeader("Asset / Build", column),
      cell: ({ row }) =>
        h("div", { class: "flex flex-col gap-0.5" }, [
          h("span", { class: "font-mono text-xs font-semibold text-highlighted" }, row.original.asset_id),
          h("span", { class: "font-mono text-[11px] text-muted" }, row.original.build_code),
        ]),
    },
    {
      accessorKey: "asset_name",
      header: ({ column }) => renderSortableHeader("Asset System & Client", column),
      cell: ({ row }) =>
        h("div", { class: "min-w-64 flex flex-col gap-1" }, [
          h("span", { class: "font-medium text-default" }, row.original.asset_name),
          h("div", { class: "flex flex-wrap items-center gap-1.5 text-xs text-muted" }, [
            h("span", {}, `${row.original.client_name} · ${row.original.site_name}`),
            h(
              "button",
              {
                type: "button",
                class:
                  "inline-flex items-center rounded-full bg-primary/10 px-2 py-0.5 font-mono text-[11px] font-medium text-primary hover:bg-primary/20 transition cursor-pointer",
                onClick: (e: MouseEvent) => {
                  e.stopPropagation();
                  onOpenChannel(row.original.channel_handle);
                },
              },
              row.original.channel_handle,
            ),
          ]),
        ]),
    },
    {
      accessorKey: "erpnext_bom_id",
      header: ({ column }) => renderSortableHeader("ERPNext BOM / Asset", column),
      cell: ({ row }) =>
        h("div", { class: "flex flex-col gap-0.5" }, [
          h("span", { class: "font-mono text-xs text-default" }, row.original.erpnext_bom_id),
          h("span", { class: "font-mono text-[11px] text-muted" }, row.original.erpnext_asset_id),
        ]),
    },
    {
      accessorKey: "system_type_label",
      header: ({ column }) => renderSortableHeader("System Type", column),
      cell: ({ row }) =>
        h(UBadge as Component, {
          label: row.original.system_type_label,
          color: "neutral",
          variant: "subtle",
        }),
    },
    {
      accessorKey: "status",
      header: ({ column }) => renderSortableHeader("Status", column),
      cell: ({ row }) => {
        const normalized = String(row.original.status || "").toLowerCase();
        const color =
          normalized === "commissioned"
            ? "success"
            : normalized === "draft"
              ? "warning"
              : "neutral";
        return h(UBadge as any, {
          label: row.original.status,
          color,
          variant: "soft",
        });
      },
    },
    {
      accessorKey: "components_count",
      header: ({ column }) => renderSortableHeader("BOM & Filters", column),
      cell: ({ row }) =>
        h("div", { class: "flex flex-col gap-0.5 text-xs" }, [
          h(
            "span",
            { class: "font-medium text-default" },
            `${row.original.components_count} BOM items · ${row.original.filter_consumables_count} filters`,
          ),
          h(
            "span",
            { class: "text-[11px] text-muted" },
            `${row.original.auto_heads_count} Auto / ${row.original.manual_heads_count} Manual heads`,
          ),
        ]),
    },
    {
      accessorKey: "total_value_kes",
      header: ({ column }) => renderSortableHeader("Assembled Value", column),
      cell: ({ row }) =>
        h("div", { class: "flex flex-col items-end gap-0.5 text-right" }, [
          h("span", { class: "font-semibold text-highlighted" }, formatCatalogKes(row.original.total_value_kes)),
          h(
            "span",
            { class: "text-[11px] text-muted" },
            `BOM ${formatCatalogKes(row.original.components_value_kes)} + Lab ${formatCatalogKes(row.original.assembly_cost_kes)}`,
          ),
        ]),
    },
    {
      id: "actions",
      header: () => h("span", { class: "sr-only" }, "Actions"),
      cell: ({ row }) =>
        h("div", { class: "flex items-center justify-end gap-1.5" }, [
          onOpenQrSticker && row.original.qr_token_id
            ? h(UButton as Component, {
                size: "xs",
                variant: "soft",
                color: "success",
                label: "QR Sticker",
                icon: "i-lucide-qr-code",
                onClick: (e: MouseEvent) => {
                  e.stopPropagation();
                  onOpenQrSticker(row.original);
                },
              })
            : null,
          onOpenAnalytics
            ? h(UButton as Component, {
                size: "xs",
                variant: "soft",
                color: "primary",
                label: "Deep Dive",
                icon: "i-lucide-activity",
                onClick: (e: MouseEvent) => {
                  e.stopPropagation();
                  onOpenAnalytics(row.original);
                },
              })
            : null,
          h(UButton as Component, {
            size: "xs",
            variant: "outline",
            color: "neutral",
            label: "Builder",
            icon: "i-lucide-wrench",
            onClick: (e: MouseEvent) => {
              e.stopPropagation();
              onOpenBuilder(row.original);
            },
          }),
        ]),
    },
  ];
}

export function getAssetTemplateColumns({
  sortBy,
  sortDir,
  components,
  onCloneTemplate,
}: {
  sortBy: Ref<SortBy>;
  sortDir: Ref<SortDir>;
  components: unknown[];
  onCloneTemplate: (row: AssetTemplateCatalogRow) => void;
}): TableColumn<AssetTemplateCatalogRow>[] {
  const [UButton, UBadge] = components;
  const { renderSortableHeader } = useSortableHeader(UButton!, sortBy, sortDir);

  return [
    {
      accessorKey: "template_name",
      header: ({ column }) => renderSortableHeader("System Template", column),
      cell: ({ row }) =>
        h("div", { class: "min-w-72 flex flex-col gap-0.5" }, [
          h("div", { class: "flex items-center gap-2" }, [
            h("span", { class: "font-medium text-default" }, row.original.template_name),
            h(UBadge as Component, {
              label: row.original.source === "backend" ? "Saved" : "Preset",
              color: row.original.source === "backend" ? "primary" : "neutral",
              variant: "soft",
              size: "xs",
            }),
          ]),
          h("span", { class: "text-xs text-muted line-clamp-2" }, row.original.description),
        ]),
    },
    {
      accessorKey: "system_type_label",
      header: ({ column }) => renderSortableHeader("System Type", column),
      cell: ({ row }) =>
        h("div", { class: "flex flex-col gap-0.5" }, [
          h(UBadge as Component, {
            label: row.original.system_type_label,
            color: "neutral",
            variant: "subtle",
          }),
          row.original.design_flow_m3h != null
            ? h(
                "span",
                { class: "text-[11px] text-muted" },
                `${row.original.design_flow_m3h} m³/h${row.original.target_tds_ppm != null ? ` · ≤${row.original.target_tds_ppm} ppm TDS` : ""}`,
              )
            : null,
        ]),
    },
    {
      accessorKey: "components_count",
      header: ({ column }) => renderSortableHeader("BOM & Auto Heads", column),
      cell: ({ row }) =>
        h("div", { class: "flex flex-col gap-0.5 text-xs" }, [
          h(
            "span",
            { class: "font-medium text-default" },
            `${row.original.components_count} components · ${row.original.filter_consumables_count} filters`,
          ),
          h("span", { class: "text-[11px] text-muted" }, `${row.original.auto_heads_count} Auto backwash heads`),
        ]),
    },
    {
      accessorKey: "checklist_items_count",
      header: ({ column }) => renderSortableHeader("Operator Checks", column),
      cell: ({ row }) =>
        h(UBadge as Component, {
          label: `${row.original.checklist_items_count} checks`,
          color: "info",
          variant: "soft",
        }),
    },
    {
      accessorKey: "estimated_total_kes",
      header: ({ column }) => renderSortableHeader("Est. Build Value", column),
      cell: ({ row }) =>
        h("div", { class: "flex flex-col items-end gap-0.5 text-right" }, [
          h("span", { class: "font-semibold text-highlighted" }, formatCatalogKes(row.original.estimated_total_kes)),
          h(
            "span",
            { class: "text-[11px] text-muted" },
            `BOM ${formatCatalogKes(row.original.estimated_components_kes)} + Lab ${formatCatalogKes(row.original.estimated_assembly_kes)}`,
          ),
        ]),
    },
    {
      id: "actions",
      header: () => h("span", { class: "sr-only" }, "Actions"),
      cell: ({ row }) =>
        h(UButton as Component, {
          size: "xs",
          variant: "solid",
          color: "primary",
          label: "Clone in Builder",
          icon: "i-lucide-copy",
          onClick: (e: MouseEvent) => {
            e.stopPropagation();
            onCloneTemplate(row.original);
          },
        }),
    },
  ];
}

export function getBomComponentColumns({
  sortBy,
  sortDir,
  components,
  onAddToBuilder,
}: {
  sortBy: Ref<SortBy>;
  sortDir: Ref<SortDir>;
  components: unknown[];
  onAddToBuilder: (row: BomComponentCatalogRow) => void;
}): TableColumn<BomComponentCatalogRow>[] {
  const [UButton, UBadge] = components;
  const { renderSortableHeader } = useSortableHeader(UButton!, sortBy, sortDir);

  return [
    {
      accessorKey: "erpnext_item_code",
      header: ({ column }) => renderSortableHeader("ERPNext Item Code", column),
      cell: ({ row }) =>
        h("div", { class: "flex flex-col gap-0.5" }, [
          h("span", { class: "font-mono text-xs font-semibold text-highlighted" }, row.original.erpnext_item_code),
          h(
            "span",
            { class: "text-[11px] text-muted" },
            row.original.source === "erpnext_live" ? "ERPNext Live Floor" : "BOM Default Catalog",
          ),
        ]),
    },
    {
      accessorKey: "item_name",
      header: ({ column }) => renderSortableHeader("Component / Consumable", column),
      cell: ({ row }) =>
        h("div", { class: "min-w-64 flex flex-col gap-0.5" }, [
          h("span", { class: "font-medium text-default" }, row.original.item_name),
          h("span", { class: "text-xs text-muted" }, `UOM: ${row.original.uom}`),
        ]),
    },
    {
      accessorKey: "category",
      header: ({ column }) => renderSortableHeader("Classification", column),
      cell: ({ row }) =>
        h(UBadge as Component, {
          label: row.original.category,
          color: row.original.is_filter_consumable ? "info" : "neutral",
          variant: "soft",
        }),
    },
    {
      accessorKey: "technology_label",
      header: ({ column }) => renderSortableHeader("Filter Technology", column),
      cell: ({ row }) => h("span", { class: "text-xs text-default" }, row.original.technology_label),
    },
    {
      accessorKey: "head_type",
      header: ({ column }) => renderSortableHeader("Head Type", column),
      cell: ({ row }) => {
        const color =
          row.original.head_type === "AUTOMATIC"
            ? "primary"
            : row.original.head_type === "MANUAL"
              ? "warning"
              : "neutral";
        return h(UBadge as Component, {
          label: row.original.head_type,
          color,
          variant: "subtle",
        });
      },
    },
    {
      accessorKey: "rated_capacity_m3",
      header: ({ column }) => renderSortableHeader("Rated Capacity", column),
      cell: ({ row }) =>
        h(
          "span",
          { class: "font-mono text-xs text-default" },
          row.original.rated_capacity_m3 != null
            ? `${row.original.rated_capacity_m3.toLocaleString("en-KE")} m³`
            : "—",
        ),
    },
    {
      accessorKey: "valuation_rate_kes",
      header: ({ column }) => renderSortableHeader("ERP Floor Rate", column),
      cell: ({ row }) =>
        h("div", { class: "text-right font-semibold text-highlighted" }, formatCatalogKes(row.original.valuation_rate_kes)),
    },
    {
      id: "actions",
      header: () => h("span", { class: "sr-only" }, "Actions"),
      cell: ({ row }) =>
        h(UButton as Component, {
          size: "xs",
          variant: "outline",
          color: "primary",
          label: "Add to Builder",
          icon: "i-lucide-plus",
          onClick: (e: MouseEvent) => {
            e.stopPropagation();
            onAddToBuilder(row.original);
          },
        }),
    },
  ];
}

export function getProductTableColumns({
  sortBy,
  sortDir,
  components,
}: {
  sortBy: Ref<SortBy>;
  sortDir: Ref<SortDir>;
  components: unknown[];
}): TableColumn<ProductTableRow>[] {
  const [UButton, UBadge, UCheckbox, UAvatar] = components;
  const { renderSortableHeader } = useSortableHeader(UButton!, sortBy, sortDir);
  return [
    {
      id: "select",
      header: ({ table }) =>
        h(UCheckbox as Component, {
          modelValue: table.getIsSomePageRowsSelected()
            ? "indeterminate"
            : table.getIsAllPageRowsSelected(),
          "onUpdate:modelValue": (value: boolean | "indeterminate") =>
            table.toggleAllPageRowsSelected(!!value),
          "aria-label": "Select all",
        }),
      cell: ({ row }) =>
        h(UCheckbox as Component, {
          modelValue: row.getIsSelected(),
          "onUpdate:modelValue": (value: boolean | "indeterminate") =>
            row.toggleSelected(!!value),
          "aria-label": "Select row",
        }),
    },
    {
      accessorKey: "id",
      header: ({ column }) => renderSortableHeader("Product #", column),
      cell: ({ row }) =>
        h("span", { class: "font-mono" }, `#${row.original.id}`),
    },
    {
      accessorKey: "name",
      header: ({ column }) => renderSortableHeader("Product", column),
      cell: ({ row }) =>
        h("div", { class: "min-w-50 flex items-center gap-3" }, [
          h(UAvatar as Component, {
            src: row.original.imageUrl,
            alt: row.original.name,
            size: "xs",
            imgClass: "object-cover",
            onError: (e: Event) => {
              const target = e.target as HTMLImageElement;
              target.src =
                "https://placehold.co/400x400/64748b/ffffff?text=N/A";
            },
          }),
          h("span", { class: "font-medium text-default" }, row.original.name),
        ]),
    },
    {
      accessorKey: "sku",
      header: ({ column }) => renderSortableHeader("SKU", column),
      cell: ({ row }) => h("span", { class: "font-mono" }, row.original.sku),
    },
    {
      accessorKey: "category",
      header: ({ column }) => renderSortableHeader("Category", column),
      cell: ({ row }) => row.original.category,
    },
    {
      accessorKey: "status",
      header: ({ column }) => renderSortableHeader("Status", column),
      cell: ({ row }) => {
        const statusMap: Record<string, string> = {
          Active: "success",
          Inactive: "warning",
          Discontinued: "danger",
        };
        const color = statusMap[row.original.status] || "neutral";
        return h(UBadge as any, {
          label: row.original.status,
          color,
          variant: "soft",
        });
      },
    },
    {
      accessorKey: "stock",
      header: ({ column }) => renderSortableHeader("Stock", column),
      cell: ({ row }) => {
        const stock = row.original.stock;
        const color =
          stock > 50 ? "success" : stock > 10 ? "warning" : "danger";
        return h(UBadge as Component, {
          label: stock.toString(),
          color,
          variant: "soft",
        });
      },
    },
    {
      accessorKey: "price",
      header: ({ column }) => renderSortableHeader("Price", column),
      cell: ({ row }) =>
        `KES ${Number(row.getValue("price") ?? 0).toLocaleString("en-KE", {
          minimumFractionDigits: 2,
          maximumFractionDigits: 2,
        })}`,
    },
  ];
}
