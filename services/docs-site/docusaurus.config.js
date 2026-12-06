// camunda-docs.leo6103.com: a personal write-up, laid out like docs.camunda.io (same tool, Docusaurus) but with its own
// name and no Camunda logo or branding, so nobody takes it for the official documentation.
// @ts-check
const config = {
  title: "Leo's Camunda IDP prototype",
  tagline: 'Camunda 8 self-managed, read top-down, and its IDP project rebuilt small with a few improvements',
  url: 'https://camunda-docs.leo6103.com',
  baseUrl: '/',
  onBrokenLinks: 'throw',
  markdown: { mermaid: true, hooks: { onBrokenMarkdownLinks: 'throw' } },
  themes: ['@docusaurus/theme-mermaid'],
  favicon: 'img/favicon.svg',
  i18n: { defaultLocale: 'en', locales: ['en'] },
  presets: [
    [
      'classic',
      /** @type {import('@docusaurus/preset-classic').Options} */
      ({
        docs: { routeBasePath: '/', sidebarPath: './sidebars.js', showLastUpdateTime: false },
        blog: false,
        theme: { customCss: './src/css/custom.css' },
      }),
    ],
  ],
  themeConfig:
    /** @type {import('@docusaurus/preset-classic').ThemeConfig} */
    ({
      colorMode: { respectPrefersColorScheme: true },
      navbar: {
        title: "Leo's Camunda IDP prototype",
        logo: { alt: 'notes', src: 'img/favicon.svg' },
        items: [
          { href: 'https://camunda-leo-idp-hub.leo6103.com', label: 'Live demo', position: 'right' },
          { href: 'https://github.com/leo6103/camunda-handson', label: 'Source', position: 'right' },
        ],
      },
      footer: {
        style: 'light',
        copyright: 'A personal study of Camunda 8.10, not affiliated with Camunda. Camunda is a trademark of Camunda Services GmbH.',
      },
      tableOfContents: { minHeadingLevel: 2, maxHeadingLevel: 3 },
      mermaid: { theme: { light: 'neutral', dark: 'dark' } },
      prism: { additionalLanguages: ['java', 'bash', 'json', 'yaml'] },
    }),
};
module.exports = config;
