import js from '@eslint/js';
import prettier from 'eslint-config-prettier';
import angular from 'angular-eslint';
import globals from 'globals';
import tseslint from 'typescript-eslint';
import stylistic from '@stylistic/eslint-plugin';
import { architecturePlugin } from './scripts/architecture.mjs';
import { localizationPlugin } from './scripts/localization.mjs';

const controlStatements = ['if', 'for', 'while', 'do', 'switch', 'try'];
const variableStatements = ['const', 'let', 'var'];

export default tseslint.config(
  {
    ignores: [
      '**/node_modules/**',
      '**/dist/**',
      '**/build/**',
      '**/coverage/**',
      '**/.angular/**',
      '.agents/**',
      '.claude/**',
      '.build/**',
      '.gradle/**',
      '.kotlin/**',
      'data/**',
      'downloads/**',
      'sessions/**',
      'profiles/**',
      // Separate Git checkout with its own lint/format/architecture gates.
    ],
  },
  js.configs.recommended,
  ...tseslint.configs.recommended,
  {
    files: ['**/*.{js,mjs,cjs,ts}'],
    plugins: { architecture: architecturePlugin },
    rules: {
      'architecture/boundaries': 'error',
      'no-var': 'error',
      'prefer-const': 'error',
    },
  },
  {
    files: [
      '*.mjs',
      'scripts/**/*.{js,mjs,cjs,ts}',
      'examples/**/*.{js,mjs,cjs,ts}',
      'packages/**/*.{js,mjs,cjs,ts}',
      'extensions/**/*.ts',
      'frontend/test/**/*.{js,mjs,cjs,ts}',
    ],
    languageOptions: { globals: globals.node },
  },
  {
    files: ['frontend/**/*.ts'],
    extends: [...angular.configs.tsRecommended],
    languageOptions: { globals: globals.browser },
    processor: angular.processInlineTemplates,
  },
  {
    // Every maintained component owns <name>/<name>.{ts,html,scss}; see "Angular frontend structure" in AGENTS.md.
    // scripts/frontend-structure.mjs checks folders, files and local resource references.
    files: ['frontend/src/**/*.ts'],
    rules: {
      '@angular-eslint/component-max-inline-declarations': ['error', { template: 0, styles: 0, animations: 0 }],
      '@angular-eslint/consistent-component-styles': ['error', 'string'],
      '@angular-eslint/relative-url-prefix': 'error',
      '@angular-eslint/use-component-view-encapsulation': 'error',
      '@angular-eslint/prefer-standalone': 'error',
      '@angular-eslint/component-selector': ['error', { type: 'element', prefix: 'app', style: 'kebab-case' }],
    },
  },
  {
    files: ['frontend/**/*.html'],
    extends: [...angular.configs.templateRecommended, ...angular.configs.templateAccessibility],
    plugins: { localization: localizationPlugin },
    rules: {
      'localization/translated-text': 'error',
    },
  },
  {
    files: ['**/*.{test,spec}.{ts,js,mjs}'],
    languageOptions: { globals: globals.node },
  },

  prettier,

  // Code readability and vertical spacing.
  {
    files: ['**/*.{js,mjs,cjs,ts}'],
    plugins: {
      '@stylistic': stylistic,
    },
    rules: {
      '@stylistic/padding-line-between-statements': [
        'error',

        // Blank lines before control statements; consecutive single-line ifs may stay together.
        { blankLine: 'always', prev: '*', next: controlStatements },
        { blankLine: 'any', prev: 'if', next: 'if' },

        // Blank lines after braced ifs and other control statements.
        {
          blankLine: 'always',
          prev: [{ selector: 'IfStatement[consequent.type="BlockStatement"]' }, 'for', 'while', 'do', 'switch', 'try'],
          next: '*',
        },

        // Blank lines before return and throw statements.
        { blankLine: 'always', prev: '*', next: ['return', 'throw'] },

        // Blank lines after variable declarations.
        { blankLine: 'always', prev: variableStatements, next: '*' },

        // Allow consecutive variable declarations.
        {
          blankLine: 'any',
          prev: variableStatements,
          next: variableStatements,
        },

        // Blank lines after imports.
        { blankLine: 'always', prev: 'import', next: '*' },
        { blankLine: 'any', prev: 'import', next: 'import' },

        // Blank lines before and after structural declarations.
        {
          blankLine: 'always',
          prev: '*',
          next: ['class', 'function', 'interface', 'type', 'enum'],
        },
        {
          blankLine: 'always',
          prev: ['class', 'function', 'interface', 'type', 'enum'],
          next: '*',
        },
      ],

      // Separate class methods while allowing grouped fields.
      '@stylistic/lines-between-class-members': [
        'error',
        {
          enforce: [
            { blankLine: 'always', prev: '*', next: 'method' },
            { blankLine: 'always', prev: 'method', next: '*' },
          ],
        },
        {
          exceptAfterOverload: true,
        },
      ],

      // Prevent excessive vertical spacing.
      '@stylistic/no-multiple-empty-lines': [
        'error',
        {
          max: 1,
          maxBOF: 0,
          maxEOF: 0,
        },
      ],

      // Allow brace-less control statements only when the body fits on a single line.
      curly: ['error', 'multi-line'],

      // Enforce consistent brace placement and multiline blocks.
      '@stylistic/brace-style': [
        'error',
        '1tbs',
        {
          allowSingleLine: false,
        },
      ],

      // Require spacing inside inline blocks.
      '@stylistic/block-spacing': ['error', 'always'],
    },
  },
);
