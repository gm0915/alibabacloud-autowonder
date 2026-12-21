import { act, cleanup, fireEvent, render, screen } from '@testing-library/react';
import type { CropperProps } from 'react-easy-crop';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import { BrandingLogoCropDialog } from './BrandingLogoCropDialog';

let cropper: CropperProps;
vi.mock('react-easy-crop', () => ({
  default: (props: CropperProps) => {
    cropper = props;
    return <img src={props.image} alt="Crop preview" onLoad={(event) => {
      props.setImageRef?.({ current: event.currentTarget });
      const percent = { x: 10, y: 20, width: 50, height: 50 };
      const pixels = { x: 64, y: 128, width: 320, height: 320 };
      props.onCropAreaChange?.(percent, pixels);
      props.onCropComplete?.(percent, pixels);
    }} />;
  },
}));

beforeEach(() => {
  vi.stubGlobal('URL', Object.assign(class extends URL {}, { createObjectURL: () => 'blob:logo', revokeObjectURL: vi.fn() }));
});

afterEach(() => {
  cleanup();
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
});

it('exports the selected pixel area to a 256px PNG and uploads once across encoding and upload', async () => {
  const drawImage = vi.fn();
  vi.spyOn(HTMLCanvasElement.prototype, 'getContext')
    .mockReturnValue({ drawImage } as unknown as CanvasRenderingContext2D);
  const encode = vi.spyOn(HTMLCanvasElement.prototype, 'toBlob').mockImplementation(function (this: HTMLCanvasElement) {
    expect([this.width, this.height]).toEqual([256, 256]);
  });
  let finishUpload!: () => void;
  const onUpload = vi.fn((_file: File) => new Promise<void>((resolve) => { finishUpload = resolve; }));
  const file = new File(['original image'], 'brand.logo.gif', { type: 'image/gif' });
  const { unmount } = render(<BrandingLogoCropDialog file={file} onCancel={vi.fn()} onUpload={onUpload} />);
  const image = await screen.findByRole('img', { name: 'Crop preview' });
  fireEvent.load(image);
  const confirm = screen.getByRole('button', { name: '确认上传' });
  const original = screen.getByRole('button', { name: '使用原图' });
  fireEvent.click(confirm);
  fireEvent.click(confirm);
  fireEvent.click(original);

  expect(drawImage).toHaveBeenCalledTimes(1);
  expect(drawImage).toHaveBeenCalledWith(image, 64, 128, 320, 320, 0, 0, 256, 256);
  expect(encode).toHaveBeenCalledTimes(1);
  expect(encode.mock.calls[0][1]).toBe('image/png');
  expect(onUpload).not.toHaveBeenCalled();

  const encoded = new Blob(['encoded crop'], { type: 'image/png' });
  await act(async () => { encode.mock.calls[0][0](encoded); });
  expect(confirm).toBeDisabled();
  expect(original).toBeDisabled();
  fireEvent.click(confirm);
  fireEvent.click(original);
  expect(onUpload).toHaveBeenCalledTimes(1);
  const uploaded = onUpload.mock.calls[0][0];
  expect(uploaded).toBeInstanceOf(File);
  expect(uploaded).toMatchObject({ name: 'brand.logo.png', type: 'image/png', size: encoded.size });
  await act(async () => { finishUpload(); });
  unmount();
  expect(URL.revokeObjectURL).toHaveBeenCalledWith('blob:logo');
});

it('recenters the controlled crop without resetting zoom and exports the new pixel area', async () => {
  const drawImage = vi.fn();
  vi.spyOn(HTMLCanvasElement.prototype, 'getContext').mockReturnValue({ drawImage } as unknown as CanvasRenderingContext2D);
  const encode = vi.spyOn(HTMLCanvasElement.prototype, 'toBlob').mockImplementation(() => {});
  const file = new File(['image'], 'brand.png', { type: 'image/png' });
  render(<BrandingLogoCropDialog file={file} onCancel={vi.fn()} onUpload={vi.fn().mockResolvedValue(undefined)} />);
  const image = await screen.findByRole('img', { name: 'Crop preview' });
  const recenter = screen.getByRole('button', { name: '一键居中' });
  expect(recenter).toBeDisabled();
  fireEvent.load(image);
  act(() => {
    cropper.onZoomChange?.(2);
    cropper.onCropChange({ x: 36, y: -20 });
  });
  expect(cropper.zoom).toBe(2);
  expect(cropper.crop).toEqual({ x: 36, y: -20 });
  const offset = { x: 40, y: 80, width: 160, height: 160 };
  const percent = { x: 10, y: 20, width: 40, height: 40 };
  act(() => {
    cropper.onCropAreaChange?.(percent, offset);
    cropper.onCropComplete?.(percent, offset);
  });
  expect(recenter).toBeEnabled();
  fireEvent.click(recenter);
  expect(cropper.crop).toEqual({ x: 0, y: 0 });
  expect(cropper.zoom).toBe(2);
  // A controlled position update emits an area change without a new drag-complete event.
  act(() => cropper.onCropAreaChange?.(
    { x: 30, y: 30, width: 40, height: 40 }, { x: 120, y: 120, width: 160, height: 160 },
  ));
  fireEvent.click(screen.getByRole('button', { name: '确认上传' }));
  expect(drawImage).toHaveBeenCalledWith(image, 120, 120, 160, 160, 0, 0, 256, 256);
  expect(recenter).toBeDisabled();
  await act(async () => { encode.mock.calls[0][0](new Blob(['crop'], { type: 'image/png' })); });
});
