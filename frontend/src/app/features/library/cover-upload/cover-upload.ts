import { LucideLoaderCircle } from '@lucide/angular';
import { Component, DestroyRef, inject, input, output, signal } from '@angular/core';
import { TranslatePipe } from '@ngx-translate/core';
import { ButtonModule } from '@openng/optimus-ui/button';
import { DialogModule } from '@openng/optimus-ui/dialog';
import { errorMessage } from '../../../core/api/api-errors.js';
import { LibraryApi } from '../../../core/api/library-api.js';

/** The server's limit for a cover; it checks the size and the content again while it reads the file. */
export const MAX_COVER_BYTES = 8 * 1024 * 1024;
export const COVER_TYPES = 'image/jpeg,image/png,image/webp,image/gif,image/avif';

/**
 * The dialog where curators and administrators choose an image as the cover of a library work. The
 * image is shown before it is sent; a refused or interrupted upload keeps the previous cover and
 * the chosen file, so it can be sent again.
 */
@Component({
  selector: 'app-cover-upload',
  imports: [LucideLoaderCircle, TranslatePipe, ButtonModule, DialogModule],
  templateUrl: './cover-upload.html',
  styleUrl: './cover-upload.scss',
})
export class CoverUpload {
  readonly libraryId = input.required<string>();
  /** The address of the stored cover, new for each image. */
  readonly saved = output<string>();
  readonly cancelled = output<void>();
  private readonly api = inject(LibraryApi);
  private readonly destroyRef = inject(DestroyRef);
  private readonly fileState = signal<File | null>(null);
  private readonly previewState = signal<string | null>(null);
  private readonly sendingState = signal(false);
  private readonly errorState = signal('');
  protected readonly accept = COVER_TYPES;
  protected readonly file = this.fileState.asReadonly();
  protected readonly preview = this.previewState.asReadonly();
  protected readonly sending = this.sendingState.asReadonly();
  protected readonly error = this.errorState.asReadonly();

  constructor() {
    this.destroyRef.onDestroy(() => this.forget());
  }

  protected choose(event: Event) {
    this.take((event.target as HTMLInputElement).files?.[0] ?? null);
  }

  /** Shows [file] before it is sent; one the server would refuse for its size is refused here. */
  protected take(file: File | null) {
    this.forget();
    this.errorState.set('');

    if (!file) {
      return;
    }

    if (file.size > MAX_COVER_BYTES) {
      this.errorState.set('coverUpload.errors.COVER_FILE_TOO_LARGE');

      return;
    }

    this.fileState.set(file);
    this.previewState.set(URL.createObjectURL(file));
  }

  /** The browser could not show the file, so it is not an image a cover can be. */
  protected unreadable() {
    this.forget();
    this.errorState.set('coverUpload.errors.INVALID_COVER_FILE');
  }

  protected async send() {
    const file = this.fileState();

    if (!file || this.sendingState()) {
      return;
    }

    this.sendingState.set(true);
    this.errorState.set('');

    try {
      const { coverUrl } = await this.api.uploadCover(this.libraryId(), file);

      if (!this.destroyRef.destroyed) {
        this.saved.emit(coverUrl);
      }
    } catch (error) {
      if (!this.destroyRef.destroyed) {
        this.errorState.set(errorMessage(error));
      }
    } finally {
      if (!this.destroyRef.destroyed) {
        this.sendingState.set(false);
      }
    }
  }

  protected close() {
    if (!this.sendingState()) {
      this.cancelled.emit();
    }
  }

  private forget() {
    const preview = this.previewState();

    if (preview) {
      URL.revokeObjectURL(preview);
    }

    this.previewState.set(null);
    this.fileState.set(null);
  }
}
