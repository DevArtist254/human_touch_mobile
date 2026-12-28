export default defineAppConfig({
  // https://ui.nuxt.com/getting-started/theme#design-system
  icon: {
    size: "1rem",
  },
  ui: {
    colors: {
      primary: "zinc",
      secondary: "cyan",
      success: "green",
      info: "cyan",
      error: "rose",
      neutral: "zinc",
    },
    card: {
      slots: {
        root: "rounded-[10px]",
        body: "!gap-0 p-4 sm:p-6 !bg-elevated/20",
        header: "bg-muted dark:bg-elevated/20",
      },
    },
    badge: {
      slots: {
        base: "rounded-[10px]",
      },
      defaultVariants: {
        color: "neutral",
        variant: "outline",
      },
    },
    button: {
      slots: {
        base: "cursor-pointer rounded-[10px]",
      },
      defaultVariants: {
        // Set default button color to neutral
        color: "neutral",
        size: "lg",
      },
    },
    input: {
      slots: {
        base: "rounded-[10px]",
      },
    },
    textarea: {
      slots: {
        base: "rounded-[10px]",
      },
    },
    modal: {
      slots: {
        content: "rounded-[10px]",
      },
    },
    alert: {
      slots: {
        root: "rounded-[10px]",
      },
    },
    dropdownMenu: {
      slots: {
        content: "rounded-[10px]",
      },
    },
    popover: {
      slots: {
        content: "rounded-[10px]",
      },
    },
    table: {
      slots: {
        root: "bg-default dark:bg-elevated/20 rounded-[10px] border border-default",
        thead: "[&>tr]:after:bg-(--ui-border)",
        th: "py-4 px-6 font-medium text-toned tracking-tight",
        td: "py-4 px-6 text-toned dark:text-muted",
        separator: 'bg-border'
      },
    },
    select: {
      slots: {
        base: "cursor-pointer rounded-[10px]",
        content: "rounded-[10px]",
      },
      defaultVariants: {
        // Set default button color to neutral
        color: "neutral",
        size: "lg",
      },
    },
    selectMenu: {
      slots: {
        base: "cursor-pointer rounded-[10px]",
        content: "rounded-[10px]",
      },
    },
  },
});
